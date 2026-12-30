package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ClosingWindowTest {
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val sent = ArrayList<Event>()
    private val client = Client(server, -1, sent::add)
    private val window = window(20)

    private fun window(id: Int): XdgToplevel {
        val surface = client.register(Surface(client, id, 4))
        val xdg = client.register(XdgSurface(client, id + 1, 6, surface))
        return client.register(XdgToplevel(client, id + 2, 6, xdg)).also { xdg.toplevel = it }
    }

    private fun askForFrame(
        window: XdgToplevel,
        callback: Int,
    ) {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(callback)
        window.surface.request(3, Args(buf, ArrayDeque()).apply { reset(0, 4) })
        window.surface.request(6, Args(ByteBuffer.allocate(0), ArrayDeque()))
    }

    private fun answered(callback: Int) = sent.any { ByteBuffer.wrap(it.bytes).order(ByteOrder.LITTLE_ENDIAN).int == callback }

    @Test
    fun aClosedWindowsProgramGetsItsFramesSoThatItCanEnd() {
        askForFrame(window, 40)
        window.close()

        server.flushClosing(window, 1)

        assertTrue(answered(40))
        assertFalse(window.surface.wantsFrame)
    }

    @Test
    fun aHiddenWindowNobodyClosedStillWaits() {
        askForFrame(window, 40)

        server.flushClosing(window, 1)

        assertFalse(answered(40))
        assertTrue(window.surface.wantsFrame)
    }

    @Test
    fun otherWindowsOfTheProgramStillWait() {
        val other = window(30)
        askForFrame(other, 41)
        window.close()

        server.flushClosing(window, 1)

        assertFalse(answered(41))
        assertTrue(other.surface.wantsFrame)
    }

    @Test
    fun aDestroyedWindowIsNeverResizedSinceItsIdsMayBelongToOtherObjects() {
        window.configure(800, 600, active = true)
        window.destroy()
        window.xdg.destroy()
        sent.clear()

        window.configure(600, 800, active = false)

        assertEquals(emptyList<Event>(), sent)
    }
}
