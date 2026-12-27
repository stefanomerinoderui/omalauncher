package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsiX11Test {
    @Test
    fun v1AndV2FlagsSelectMailboxAndX11() {
        assertFalse(wsiIsX11(op = 1, flags = 2))
        assertTrue(wsiIsMailbox(op = 1, flags = 1))
        assertFalse(wsiIsMailbox(op = 1, flags = 0))

        assertTrue(wsiIsX11(op = 5, flags = 2))
        assertFalse(wsiIsMailbox(op = 5, flags = 2))
        assertTrue(wsiIsX11(op = 5, flags = 3))
        assertTrue(wsiIsMailbox(op = 5, flags = 3))
    }

    @Test
    fun firstWsiPresentCreatesAndMapsAnX11ToplevelWithoutShmCommit() {
        val created = ArrayList<XdgToplevel>()
        val mapped = ArrayList<XdgToplevel>()
        val hooks =
            object : WindowManagerHooks {
                override fun toplevelCreated(toplevel: XdgToplevel) {
                    created += toplevel
                }

                override fun toplevelMapped(toplevel: XdgToplevel) {
                    mapped += toplevel
                }

                override fun toplevelDestroyed(toplevel: XdgToplevel) = Unit

                override fun toplevelDrew(toplevel: XdgToplevel) = Unit

                override fun clientUnitsChanged(client: Client) = Unit

                override fun toplevelLimitsChanged(toplevel: XdgToplevel) = Unit
            }
        val server = WaylandServer("/tmp/unused", hooks)
        val client = Client(server, -1) { }
        val surface = client.register(Surface(client, 20, 4))
        val xdg = XdgSurface(client, 0, 1, surface)
        val toplevel = XdgToplevel(client, 0, 1, xdg)
        xdg.toplevel = toplevel

        surface.attachExternalWsi()
        assertTrue(surface.wsi?.external == true)
        val swapchain = WsiSwapchain(ptr = 1L, width = 1280, height = 720, mailbox = false)
        surface.presented(WsiFrame(swapchain, index = 0, fence = -1))

        assertEquals(listOf(toplevel), created)
        assertEquals(listOf(toplevel), mapped)
        assertEquals(1280, surface.bufferWidth)
        assertEquals(720, surface.bufferHeight)
        assertNotNull(surface.wsi?.advance())

        surface.detachExternalWsi()
        assertFalse(surface.wsi?.external == true)
    }
}
