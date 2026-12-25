package dev.omalauncher.xwayland

import dev.omalauncher.wayland.Geometry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class X11Test {
    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun setupReply(): ByteArray {
        val vendor = "omalauncher".toByteArray()
        val vendorPadded = vendor.copyOf(pad4(vendor.size))
        val screenAt = 32 + vendorPadded.size + 8
        val body = le(screenAt + 40)
        body.putInt(0, 11)
        body.putInt(4, 0x400000)
        body.putInt(8, 0x1fffff)
        body.putShort(16, vendor.size.toShort())
        body.put(21, 1)
        body.put(32, 0)
        for (i in vendor.indices) body.put(32 + i, vendor[i])
        body.putInt(screenAt, 0x2a3)
        body.putShort(screenAt + 20, 1280)
        body.putShort(screenAt + 22, 720)
        val out = le(8 + body.capacity())
        out.put(0, 1)
        out.putShort(6, (body.capacity() / 4).toShort())
        for (i in 0 until body.capacity()) out.put(8 + i, body.get(i))
        return out.array()
    }

    @Test
    fun setupGivesRootAndIdRange() {
        val connection = X11Connection(ByteArrayInputStream(setupReply()), ByteArrayOutputStream())
        assertTrue(connection.connect())
        assertEquals(0x2a3, connection.setup.root)
        assertEquals(1280, connection.setup.width)
        assertEquals(0x400000, connection.setup.idBase)
    }

    @Test
    fun windowsOfOneProgramHaveOneOwner() {
        val connection = X11Connection(ByteArrayInputStream(setupReply()), ByteArrayOutputStream())
        connection.connect()
        assertEquals(connection.setup.owner(0x600001), connection.setup.owner(0x600042))
        assertNotEquals(connection.setup.owner(0x600001), connection.setup.owner(0x800001))
    }

    @Test
    fun requestLengthIsInWords() {
        val request = xInternAtom("WM_S0")
        assertEquals(XOp.INTERN_ATOM, request[0].toInt())
        assertEquals(request.size / 4, ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN).getShort(2).toInt())
        assertEquals(0, request.size % 4)
    }

    @Test
    fun configureWindowCarriesMaskAndValues() {
        val request = xConfigureWindow(7, XConfigure.WIDTH or XConfigure.HEIGHT, 640, 480)
        val buf = ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(7, buf.getInt(4))
        assertEquals(0xc, buf.getShort(8).toInt())
        assertEquals(640, buf.getInt(12))
        assertEquals(480, buf.getInt(16))
    }

    @Test
    fun changePropertyCountsUnitsNotBytes() {
        val request = xChangeProperty(3, 4, 5, 32, ByteArray(8))
        val buf = ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(request.size / 4, buf.getShort(2).toInt())
        assertEquals(32, request[16].toInt())
        assertEquals(2, buf.getInt(20))
        assertEquals(32, request.size)
    }

    @Test
    fun clientMessageIsAThirtyTwoByteEvent() {
        val request = xClientMessage(9, 300, 1, 2)
        assertEquals(XOp.SEND_EVENT, request[0].toInt())
        assertEquals(44, request.size)
        assertEquals(XEventType.CLIENT_MESSAGE, request[12].toInt())
    }

    @Test
    fun configureNotifyTellsTheWindowItsOwnRect() {
        val request = ByteBuffer.wrap(xConfigureNotify(9, Geometry(-3, 29, 694, 768), borderWidth = 1)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(XMask.STRUCTURE_NOTIFY, request.getInt(8))
        val event = XEvent(request.array().copyOfRange(12, 44))
        assertEquals(XEventType.CONFIGURE_NOTIFY, event.type)
        assertEquals(9, event.u32(8))
        assertEquals(Geometry(-3, 29, 694, 768), configuredRect(event))
        assertEquals(1, event.u16(24))
    }

    @Test
    fun repliesAreMatchedBySequenceAndEventsAreQueued() {
        val event = ByteArray(32).also { it[0] = XEventType.MAP_REQUEST.toByte() }
        val reply = le(32).also {
            it.put(0, 1)
            it.putShort(2, 1)
            it.putInt(8, 77)
        }
        val connection = X11Connection(ByteArrayInputStream(setupReply() + event + reply.array()), ByteArrayOutputStream())
        connection.connect()
        assertEquals(77, connection.atom("FOO"))
        assertEquals(XEventType.MAP_REQUEST, connection.nextEvent().type)
    }

    @Test
    fun propertyValueIsTrimmedToItsLength() {
        val text = "xterm".toByteArray()
        val reply = le(32 + 8)
        reply.put(0, 1)
        reply.put(1, 8)
        reply.putShort(2, 1)
        reply.putInt(4, 2)
        reply.putInt(8, 31)
        reply.putInt(16, text.size)
        for (i in text.indices) reply.put(32 + i, text[i])
        val connection = X11Connection(ByteArrayInputStream(setupReply() + reply.array()), ByteArrayOutputStream())
        connection.connect()
        val property = connection.property(5, 39)!!
        assertEquals("xterm", property.text())
        assertArrayEquals(text, property.value)
    }
}
