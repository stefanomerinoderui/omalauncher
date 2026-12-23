package dev.omalauncher.linux

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.RouteInfo
import android.os.Build
import android.util.Log
import dev.omalauncher.upgrade.writeAtomically
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

class LinuxRoutes(
    context: Context,
    private val dir: File,
) {
    data class Route(
        val device: String,
        val destination: InetAddress,
        val prefix: Int,
        val gateway: InetAddress?,
    )

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var started = false

    val binds: Map<String, File> by lazy {
        if (runCatching { File(PROC_NET, IPV4).readText() }.isSuccess) return@lazy emptyMap()
        write(emptyList())
        mapOf(PROC_NET to dir)
    }

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(
                network: Network,
                properties: LinkProperties,
            ) = write(routes(properties))

            override fun onLost(network: Network) = write(emptyList())
        }

    fun start() {
        if (started || binds.isEmpty()) return
        started = true
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "can't follow the network's routes", it) }
    }

    private fun routes(properties: LinkProperties): List<Route> {
        val own = properties.linkAddresses.map { it.address }
        return properties.routes
            .filter { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || it.type == RouteInfo.RTN_UNICAST }
            .mapNotNull { route ->
                val device = route.`interface` ?: properties.interfaceName ?: return@mapNotNull null
                Route(device, route.destination.address, route.destination.prefixLength, route.gateway).withGateway(own)
            }
    }

    private fun write(routes: List<Route>) {
        replace(IPV4, ipv4(routes))
        replace(IPV6, ipv6(routes))
    }

    private fun replace(
        name: String,
        text: String,
    ) {
        val file = File(dir, name)
        if (runCatching { file.readText() }.getOrNull() == text) return
        runCatching { writeAtomically(file, text.toByteArray()) }
            .onFailure { Log.w(TAG, "can't write ${file.path}", it) }
    }

    companion object {
        private const val TAG = "routes"
        private const val PROC_NET = "/proc/net"
        private const val IPV4 = "route"
        private const val IPV6 = "ipv6_route"
        private const val IPV4_HEADER = "Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\t\tMTU\tWindow\tIRTT"
        private const val RTF_UP = 1
        private const val RTF_GATEWAY = 2
        private const val RTF_HOST = 4
        private const val IPV4_BITS = 32
        private const val IPV6_BITS = 128
        private const val IPV6_METRIC = 1024

        private val Route.usedGateway get() = gateway?.takeUnless { it.isAnyLocalAddress }

        internal fun Route.withGateway(own: List<InetAddress>): Route =
            if (prefix != 0 || usedGateway != null) {
                this
            } else {
                copy(gateway = own.firstOrNull { it.javaClass == destination.javaClass && !it.isLinkLocalAddress })
            }

        internal fun ipv4(routes: List<Route>): String =
            (listOf(IPV4_HEADER) + routes.filter { it.destination is Inet4Address }.map(::ipv4Line))
                .joinToString("\n", postfix = "\n")

        private fun ipv4Line(route: Route): String {
            val mask = ByteArray(Int.SIZE_BYTES) { octetMask(route.prefix, it) }
            val gateway = route.usedGateway?.address ?: ByteArray(Int.SIZE_BYTES)
            val flags = "%04X".format(flags(route, IPV4_BITS))
            return listOf(route.device, reversedHex(route.destination.address), reversedHex(gateway), flags, 0, 0, 0, reversedHex(mask), 0, 0, 0)
                .joinToString("\t")
        }

        internal fun ipv6(routes: List<Route>): String =
            routes.filter { it.destination is Inet6Address }.joinToString("") { route ->
                val none = "0".repeat(IPV6_BITS / 4)
                val gateway = route.usedGateway?.address?.let(::hex) ?: none
                "%s %02x %s 00 %s %08x %08x %08x %08x %8s\n".format(
                    hex(route.destination.address), route.prefix, none, gateway, IPV6_METRIC, 0, 0, flags(route, IPV6_BITS), route.device,
                )
            }

        private fun flags(
            route: Route,
            bits: Int,
        ) = RTF_UP or (if (route.usedGateway != null) RTF_GATEWAY else 0) or (if (route.prefix == bits) RTF_HOST else 0)

        private fun octetMask(
            prefix: Int,
            index: Int,
        ): Byte = (0xFF shl (8 - (prefix - index * 8).coerceIn(0, 8))).toByte()

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        private fun reversedHex(bytes: ByteArray) = hex(bytes.reversedArray()).uppercase()
    }
}
