package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MissedSizeTest {
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val sent = ArrayList<Event>()
    private val client = Client(server, -1, sent::add)
    private val surface = client.register(Surface(client, 20, 4))
    private val xdg = client.register(XdgSurface(client, 21, 6, surface))
    private val window = client.register(XdgToplevel(client, 22, 6, xdg)).also { xdg.toplevel = it }

    private fun args(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun drawsAt(
        width: Int,
        height: Int,
    ) {
        xdg.initialCommitDone = false
        xdg.request(3, args(0, 0, width, height))
        xdg.onCommit()
        xdg.mapped = true
    }

    private fun sizesTold() =
        sent.mapNotNull {
            val buf = ByteBuffer.wrap(it.bytes).order(ByteOrder.LITTLE_ENDIAN)
            val toWindow = buf.int == window.id && buf.int and 0xffff == 0
            if (toWindow) buf.int to buf.int else null
        }

    @Test
    fun aProgramStillDrawingAtItsOldSizeHearsTheNewOneAgain() {
        drawsAt(1220, 1220)
        window.configure(2712, 1220, true)

        assertTrue(window.repeatMissedSize())

        assertEquals(listOf(2712 to 1220, 2712 to 1220), sizesTold())
    }

    @Test
    fun aProgramThatTookTheSizeIsLeftAlone() {
        window.configure(2712, 1220, true)
        drawsAt(2712, 1220)

        assertFalse(window.repeatMissedSize())

        assertEquals(listOf(2712 to 1220), sizesTold())
    }

    @Test
    fun aWindowThatHasNotDrawnYetIsLeftAlone() {
        window.configure(2712, 1220, true)

        assertFalse(window.repeatMissedSize())
    }
}
