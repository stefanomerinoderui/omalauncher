package dev.omalauncher.wayland

class XwaylandShellResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "xwayland_shell_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.usePixelUnits()
                client.register(XwaylandSurfaceResource(client, newId, version, surface))
            }
        }
    }
}

class XwaylandSurfaceResource(
    client: Client,
    id: Int,
    version: Int,
    private val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "xwayland_surface_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                val low = args.uint().toLong() and 0xffffffffL
                val high = args.uint().toLong() and 0xffffffffL
                client.server.xwayland?.surfaceSerial(surface, low or (high shl 32))
            }
            1 -> destroy()
        }
    }
}

interface XwaylandHooks {
    fun surfaceSerial(
        surface: Surface,
        serial: Long,
    )

    fun surfaceOf(windowId: Int): Surface? = null

    fun isUnmapped(windowId: Int): Boolean = false
}
