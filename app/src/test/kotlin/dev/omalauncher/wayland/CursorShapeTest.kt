package dev.omalauncher.wayland

import android.view.PointerIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CursorShapeTest {
    private val sent = ArrayList<Event>()
    private val client = Client(WaylandServer("/tmp/unused", IdleHooks), -1, sent::add)
    private val pointer = client.register(PointerResource(client, 10, 5))
    private val manager = client.register(CursorShapeManagerResource(client, 11, 2))

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun device(id: Int): CursorShapeDeviceResource {
        manager.request(1, argsOf(id, pointer.id))
        return client.get<CursorShapeDeviceResource>(id)!!
    }

    @Test
    fun aNamedShapeReplacesThePictureAndAPictureReplacesTheShape() {
        val picture = client.register(Surface(client, 20, 4))
        val device = device(12)
        pointer.request(0, argsOf(1, picture.id, 0, 0))
        device.request(1, argsOf(1, 9))
        assertEquals(CursorShape.Named(PointerIcon.TYPE_TEXT), client.cursor)
        assertNull(client.cursorRole)

        (picture.role as CursorRole).contentChanged()
        assertEquals(CursorShape.Named(PointerIcon.TYPE_TEXT), client.cursor)

        pointer.request(0, argsOf(1, 0, 0, 0))
        assertEquals(CursorShape.Hidden, client.cursor)
    }

    @Test
    fun aShapeForAPointerThatIsGoneDoesNothing() {
        val device = device(12)
        pointer.request(1, argsOf())
        device.request(1, argsOf(1, 4))
        assertEquals(CursorShape.System, client.cursor)
    }

    @Test
    fun aShapeForAPenThatIsNotOverTheProgramDoesNothing() {
        val tool = client.register(TabletToolResource(client, 30, 1, TABLET_TOOL_PEN))
        manager.request(2, argsOf(31, tool.id))
        client.get<CursorShapeDeviceResource>(31)!!.request(1, argsOf(1, 4))
        assertEquals(CursorShape.System, client.cursor)
    }

    @Test
    fun everyShapeOfTheProtocolHasAnIcon() {
        for (shape in 1..36) assertTrue("$shape", pointerIconType(shape, 2) != null)
        assertEquals(PointerIcon.TYPE_ARROW, pointerIconType(1, 1))
        assertEquals(PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW, pointerIconType(29, 1))
        assertEquals(PointerIcon.TYPE_ZOOM_OUT, pointerIconType(34, 1))
    }

    @Test
    fun otherShapesAreAnError() {
        for (shape in listOf(-1, 0, 37)) assertNull(pointerIconType(shape, 2))
        for (shape in listOf(35, 36)) assertNull(pointerIconType(shape, 1))
        val device = device(12)
        sent.clear()
        device.request(1, argsOf(1, 99))
        assertEquals(CursorShape.System, client.cursor)
        val error = ByteBuffer.wrap(sent.first().bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, error.getInt(0))
        assertEquals(device.id, error.getInt(8))
        assertEquals(1, error.getInt(12))
    }
}

private object IdleHooks : WindowManagerHooks {
    override fun toplevelCreated(toplevel: XdgToplevel) = Unit

    override fun toplevelMapped(toplevel: XdgToplevel) = Unit

    override fun toplevelDestroyed(toplevel: XdgToplevel) = Unit

    override fun toplevelDrew(toplevel: XdgToplevel) = Unit

    override fun clientUnitsChanged(client: Client) = Unit

    override fun toplevelLimitsChanged(toplevel: XdgToplevel) = Unit
}
