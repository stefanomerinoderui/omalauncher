package dev.omalauncher.xwayland

import dev.omalauncher.wayland.Geometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XwmGeometryTest {
    private fun event(
        type: Int,
        at: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): XEvent {
        val buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, type.toByte())
        buf.putShort(at, x.toShort()).putShort(at + 2, y.toShort()).putShort(at + 4, width.toShort()).putShort(at + 6, height.toShort())
        return XEvent(buf.array())
    }

    @Test
    fun createNotifyGivesTheWindowRect() {
        assertEquals(Geometry(-5, 40, 300, 200), createdRect(event(XEventType.CREATE_NOTIFY, 12, -5, 40, 300, 200)))
    }

    @Test
    fun configureNotifyGivesTheNewRect() {
        assertEquals(Geometry(120, 64, 640, 48000), configuredRect(event(XEventType.CONFIGURE_NOTIFY, 16, 120, 64, 640, 48000)))
    }

    private fun sizeHints(
        flags: Int,
        min: Pair<Int, Int>,
        max: Pair<Int, Int>,
    ) = XProperty(41, 32, xBody(flags, 0, 0, 0, 0, min.first, min.second, max.first, max.second, 0, 0, 0, 0, 0, 0, 0, 0, 0))

    @Test
    fun equalSizeLimitsFixTheSize() {
        assertTrue(hasFixedSize(sizeHints(0x234, 314 to 360, 314 to 360)))
    }

    @Test
    fun aWindowWithRoomBetweenItsLimitsCanBeResized() {
        assertFalse(hasFixedSize(sizeHints(0x30, 314 to 360, 314 to 900)))
        assertFalse(hasFixedSize(sizeHints(0x30, 0 to 0, 0 to 0)))
    }

    @Test
    fun limitsCountOnlyWhenBothAreSet() {
        assertFalse(hasFixedSize(sizeHints(0x10, 314 to 360, 314 to 360)))
        assertFalse(hasFixedSize(sizeHints(0x20, 314 to 360, 314 to 360)))
        assertFalse(hasFixedSize(XProperty(41, 32, xBody(0x30))))
    }

    @Test
    fun aPongNamesTheWindowThatAnswered() {
        val ping = 77
        val pong = clientMessage(5, ping, 0, 0x600002)
        assertEquals(0x600002, pongedWindow(pong, ping))
        assertNull(pongedWindow(clientMessage(5, 78, 0, 0x600002), ping))
    }

    private fun clientMessage(
        type: Int,
        vararg data: Int,
    ) = XEvent(xClientMessage(1, type, *data).copyOfRange(12, 44))
}
