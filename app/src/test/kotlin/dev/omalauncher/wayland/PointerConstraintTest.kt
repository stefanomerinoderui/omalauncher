package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val LOCK = 1
private const val CONFINE = 2
private const val PERSISTENT = 2

class PointerConstraintTest {
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val sent = ArrayList<Event>()
    private val client = Client(server, -1, sent::add)
    private val window = window(20)
    private val constraints = client.register(PointerConstraintsResource(client, 10, 1))

    private fun window(id: Int): XdgToplevel {
        val surface = client.register(Surface(client, id, 4))
        val xdg = client.register(XdgSurface(client, id + 1, 6, surface))
        return client.register(XdgToplevel(client, id + 2, 6, xdg)).also { xdg.toplevel = it }
    }

    private fun args(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun constrain(
        how: Int,
        id: Int,
        on: XdgToplevel = window,
    ) = constraints.request(how, args(id, on.surface.id, 0, 0, PERSISTENT))

    private fun activated(id: Int) =
        sent.any {
            val buf = ByteBuffer.wrap(it.bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.int == id && buf.int and 0xffff == 0
        }

    @Test
    fun aGameThatChangesFromLockingToConfiningTheHeldMouseGetsIt() {
        constrain(LOCK, 40)
        server.input.setPointerCapture(window, true)
        assertTrue(activated(40))
        assertNull(server.input.confined)

        client.objects.getValue(40).request(1, args(300 * 256, 200 * 256))
        client.objects.getValue(40).request(0, args())
        constrain(CONFINE, 41)

        assertTrue(activated(41))
        val at = server.input.confined!!
        assertSame(window.surface, at.surface)
        assertEquals(300f, at.x)
        assertEquals(200f, at.y)
    }

    @Test
    fun aConstraintWaitsUntilItsWindowHoldsTheMouse() {
        constrain(CONFINE, 40)
        assertFalse(activated(40))

        server.input.setPointerCapture(window, true)
        server.input.setPointerCapture(window, false)
        client.objects.getValue(40).request(0, args())
        constrain(CONFINE, 41)

        assertFalse(activated(41))
    }

    @Test
    fun anotherWindowsConstraintDoesNotTakeTheHeldMouse() {
        server.input.setPointerCapture(window, true)

        constrain(CONFINE, 40, on = window(30))

        assertFalse(activated(40))
    }

    @Test
    fun aConfinedPointerReachesTheWholeOfASurfaceWithAStretchedPicture() {
        window.surface.setSource(SourceRect(0f, 0f, 1f, 1f))
        window.surface.setDestination(2712, 1220)
        window.surface.request(6, args())
        constrain(CONFINE, 40)
        server.input.setPointerCapture(window, true)

        server.input.capturedMotion(100f, 50f)
        val moved = server.input.confined!!
        assertEquals(1456f, moved.x)
        assertEquals(660f, moved.y)

        server.input.capturedMotion(9000f, 9000f)
        val edge = server.input.confined!!
        assertEquals(2711f, edge.x)
        assertEquals(1219f, edge.y)
    }
}
