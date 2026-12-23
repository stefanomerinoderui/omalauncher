package dev.omalauncher.linux

import dev.omalauncher.linux.LinuxRoutes.Companion.withGateway
import dev.omalauncher.linux.LinuxRoutes.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class LinuxRoutesTest {
    private fun ip(s: String) = InetAddress.getByName(s)

    private fun route(
        destination: String,
        prefix: Int,
        gateway: String? = null,
    ) = Route("wlan0", ip(destination), prefix, gateway?.let(::ip))

    private fun ipv4Fields(route: Route) = LinuxRoutes.ipv4(listOf(route)).lines()[1].split("\t")

    @Test fun theDefaultRouteNamesItsGatewayInTheKernelsByteOrder() =
        assertEquals(
            listOf("wlan0", "00000000", "0101A8C0", "0003", "0", "0", "0", "00000000", "0", "0", "0"),
            ipv4Fields(route("0.0.0.0", 0, "192.168.1.1")),
        )

    @Test fun theLocalNetworkHasNoGateway() {
        val expected = listOf("wlan0", "0001A8C0", "00000000", "0001", "0", "0", "0", "00FFFFFF", "0", "0", "0")
        assertEquals(expected, ipv4Fields(route("192.168.1.0", 24)))
        assertEquals(expected, ipv4Fields(route("192.168.1.0", 24, "0.0.0.0")))
    }

    @Test fun masksEndInsideAnOctet() {
        assertEquals("0000F0FF", ipv4Fields(route("172.16.0.0", 12))[7])
        assertEquals("FFFFFFFF", ipv4Fields(route("192.0.2.1", 32))[7])
        assertEquals("0005", ipv4Fields(route("192.0.2.1", 32))[3])
    }

    @Test fun ipv6RoutesAreWrittenLikeTheKernels() =
        assertEquals(
            "${"0".repeat(32)} 00 ${"0".repeat(32)} 00 fe800000000000000000000000000001 00000400 00000000 00000000 00000003    wlan0\n",
            LinuxRoutes.ipv6(listOf(route("::", 0, "fe80::1"))),
        )

    @Test fun eachFamilyGoesToItsOwnFile() {
        val both = listOf(route("0.0.0.0", 0, "192.0.2.1"), route("2001:db8::", 32))
        assertEquals(2, LinuxRoutes.ipv4(both).trimEnd().lines().size)
        assertEquals(1, LinuxRoutes.ipv6(both).trimEnd().lines().size)
    }

    @Test fun withoutANetworkThereAreNoRoutes() {
        assertEquals(1, LinuxRoutes.ipv4(emptyList()).trimEnd().lines().size)
        assertEquals("", LinuxRoutes.ipv6(emptyList()))
    }

    @Test fun aDefaultRouteWithoutAGatewayGetsThePhonesAddress() {
        val own = listOf(ip("fe80::2"), ip("2001:db8::2"), ip("10.0.0.2"))
        assertEquals(ip("10.0.0.2"), route("0.0.0.0", 0).withGateway(own).gateway)
        assertEquals(ip("10.0.0.2"), route("0.0.0.0", 0, "0.0.0.0").withGateway(own).gateway)
        assertEquals(ip("2001:db8::2"), route("::", 0).withGateway(own).gateway)
    }

    @Test fun otherRoutesKeepTheirGateway() {
        val own = listOf(ip("10.0.0.2"))
        assertEquals(ip("10.0.0.1"), route("0.0.0.0", 0, "10.0.0.1").withGateway(own).gateway)
        assertNull(route("10.0.0.0", 24).withGateway(own).gateway)
    }
}
