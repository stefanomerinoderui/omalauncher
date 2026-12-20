package dev.omalauncher.xwayland

import dev.omalauncher.wayland.Geometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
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
}
