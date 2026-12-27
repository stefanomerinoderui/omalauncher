package dev.omalauncher.xwayland

import dev.omalauncher.wayland.Geometry
import dev.omalauncher.wayland.Size
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(Size(314, 360), fixedSizeOf(sizeHints(0x234, 314 to 360, 314 to 360)))
    }

    @Test
    fun aWindowWithRoomBetweenItsLimitsCanBeResized() {
        assertNull(fixedSizeOf(sizeHints(0x30, 314 to 360, 314 to 900)))
        assertNull(fixedSizeOf(sizeHints(0x30, 0 to 0, 0 to 0)))
    }

    @Test
    fun limitsCountOnlyWhenBothAreSet() {
        assertNull(fixedSizeOf(sizeHints(0x10, 314 to 360, 314 to 360)))
        assertNull(fixedSizeOf(sizeHints(0x20, 314 to 360, 314 to 360)))
        assertNull(fixedSizeOf(XProperty(41, 32, xBody(0x30))))
    }

    @Test
    fun aMinimumSizeCountsWithoutAMaximum() {
        assertEquals(Size(900, 1800), minimumSizeOf(sizeHints(0x10, 900 to 1800, 0 to 0)))
        assertNull(minimumSizeOf(sizeHints(0x20, 900 to 1800, 0 to 0)))
        assertNull(minimumSizeOf(sizeHints(0x10, 0 to 0, 0 to 0)))
        assertNull(minimumSizeOf(sizeHints(0x10, 900 to 1_000_000, 0 to 0)))
    }

    private fun stateRequest(
        action: Int,
        first: Int,
        second: Int = 0,
    ) = XEvent(
        ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).also {
            it.put(0, XEventType.CLIENT_MESSAGE.toByte())
            it.putInt(12, action).putInt(16, first).putInt(20, second)
        }.array(),
    )

    @Test
    fun aProgramAsksToEnterAndLeaveAState() {
        val fullscreen = 300
        assertEquals(true, requestedState(stateRequest(1, fullscreen), fullscreen, now = false))
        assertEquals(false, requestedState(stateRequest(0, 299, fullscreen), fullscreen, now = true))
        assertEquals(true, requestedState(stateRequest(2, fullscreen), fullscreen, now = false))
        assertEquals(false, requestedState(stateRequest(2, fullscreen), fullscreen, now = true))
    }

    @Test
    fun anotherStateChangesNothing() {
        assertEquals(true, requestedState(stateRequest(0, 299), 300, now = true))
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

    private fun covered(
        rects: Map<Int, Geometry>,
        parents: Map<Int, Int>,
        managed: Int = 2,
    ) = coveredWindow(4, { it == managed }, parents::get, rects::get)

    private val screen = Geometry(0, 0, 1280, 720)

    @Test
    fun aGamesInnerWindowIsShownAsTheWindowItFills() {
        val parents = mapOf(4 to 3, 3 to 2, 2 to 1, 1 to 0)
        assertEquals(2, covered(mapOf(4 to screen, 3 to screen, 2 to Geometry(50, 60, 1280, 720), 1 to Geometry(0, 0, 2712, 1220)), parents))
    }

    @Test
    fun anInnerWindowThatLeavesRoomIsNotShownAsTheWholeWindow() {
        val parents = mapOf(4 to 2, 2 to 1, 1 to 0)
        assertNull(covered(mapOf(4 to Geometry(0, 0, 640, 720), 2 to screen, 1 to screen), parents))
        assertNull(covered(mapOf(4 to Geometry(0, 30, 1280, 720), 2 to screen, 1 to screen), parents))
    }

    @Test
    fun anInnerWindowOutsideAnyKnownWindowIsNotFound() {
        val parents = mapOf(4 to 2, 2 to 1, 1 to 0)
        assertNull(covered(mapOf(4 to screen, 2 to screen, 1 to screen), parents, managed = 9))
        assertNull(covered(emptyMap(), parents))
    }
}
