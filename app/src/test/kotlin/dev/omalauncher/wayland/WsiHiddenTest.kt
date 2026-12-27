package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WsiHiddenTest {
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val client = Client(server, -1) { }
    private val surface = client.register(Surface(client, 20, 4))
    private val swapchain = WsiSwapchain(ptr = 1L, width = 1280, height = 720, mailbox = false)

    private fun frame(index: Int) = WsiFrame(swapchain, index, fence = -1).also { it.inPlane = true }

    @Test
    fun framesQueuedForAWindowThatWentAwayAreAllTaken() {
        val frames = List(3, ::frame).onEach(surface::presented)

        assertTrue(advanceHidden(server, surface))
        assertSame(frames[0], surface.wsi?.shown)
        assertTrue(advanceHidden(server, surface))
        assertFalse(advanceHidden(server, surface))
        assertSame(frames[2], surface.wsi?.shown)
        assertEquals(false, surface.wsi?.waiting)
    }

    @Test
    fun aSurfaceWithoutFramesNeedsNothing() {
        assertFalse(advanceHidden(server, surface))
    }
}
