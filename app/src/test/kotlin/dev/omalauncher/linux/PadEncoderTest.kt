package dev.omalauncher.linux

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PadEncoderTest {
    private data class Record(
        val type: Int,
        val code: Int,
        val value: Int,
    )

    private fun records(bytes: ByteArray): List<Record> {
        assertEquals(0, bytes.size % PadEncoder.RECORD_SIZE)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return List(bytes.size / PadEncoder.RECORD_SIZE) {
            buffer.position(it * PadEncoder.RECORD_SIZE + 16)
            Record(buffer.short.toInt(), buffer.short.toInt(), buffer.int)
        }
    }

    private fun PadEncoder.take(length: Int) = records(bytes.copyOf(length))

    private val sync = Record(0, 0, 0)

    @Test
    fun aButtonIsBtnSouthAndEndsWithSync() {
        val encoder = PadEncoder()
        assertEquals(listOf(Record(1, 0x130, 1), sync), encoder.take(encoder.button(KeyEvent.KEYCODE_BUTTON_A, true, 1000)))
        assertEquals(listOf(Record(1, 0x130, 0), sync), encoder.take(encoder.button(KeyEvent.KEYCODE_BUTTON_A, false, 1016)))
    }

    @Test
    fun timestampsAreSecondsAndMicroseconds() {
        val encoder = PadEncoder()
        encoder.button(KeyEvent.KEYCODE_BUTTON_B, true, 12_345)
        val buffer = ByteBuffer.wrap(encoder.bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(12L, buffer.long)
        assertEquals(345_000L, buffer.long)
    }

    @Test
    fun aRepeatedPressAndUnknownKeysSendNothing() {
        val encoder = PadEncoder()
        encoder.button(KeyEvent.KEYCODE_BUTTON_X, true, 0)
        assertEquals(0, encoder.button(KeyEvent.KEYCODE_BUTTON_X, true, 10))
        assertEquals(0, encoder.button(KeyEvent.KEYCODE_A, true, 10))
        assertNull(PadEncoder.buttonCode(KeyEvent.KEYCODE_BUTTON_L2))
    }

    @Test
    fun faceButtonsFollowTheXboxLayout() {
        assertEquals(0x133, PadEncoder.buttonCode(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(0x134, PadEncoder.buttonCode(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(0x13d, PadEncoder.buttonCode(KeyEvent.KEYCODE_BUTTON_THUMBL))
    }

    @Test
    fun onlyAxesThatChangedAreSent() {
        val encoder = PadEncoder()
        assertEquals(
            listOf(Record(3, 0, 32767), Record(3, 0x10, -1), sync),
            encoder.take(encoder.motion(PadAxes(x = 1f, hatX = -1f), 0)),
        )
        assertEquals(0, encoder.motion(PadAxes(x = 1f, hatX = -1f), 5))
        assertEquals(listOf(Record(3, 0, 0), sync), encoder.take(encoder.motion(PadAxes(hatX = -1f), 10)))
    }

    @Test
    fun sticksCoverTheWholeRangeAndRestInADeadzone() {
        val encoder = PadEncoder()
        val sent = encoder.take(encoder.motion(PadAxes(x = -1f, y = 0.01f, ry = 1f, leftTrigger = 1f, rightTrigger = 0.5f), 0))
        assertEquals(
            listOf(Record(3, 0, -32768), Record(3, 2, 255), Record(3, 4, 32767), Record(3, 5, 128), sync),
            sent,
        )
    }

    @Test
    fun neutralLiftsWhatIsHeld() {
        val encoder = PadEncoder()
        encoder.button(KeyEvent.KEYCODE_BUTTON_A, true, 0)
        encoder.motion(PadAxes(y = 1f), 0)
        assertEquals(listOf(Record(1, 0x130, 0), Record(3, 1, 0), sync), encoder.take(encoder.neutral(50)))
        assertEquals(0, encoder.neutral(60))
    }

    @Test
    fun aPadWithoutAHatAxisMovesTheHatWithItsKeys() {
        val encoder = PadEncoder()
        assertEquals(listOf(Record(3, 0x10, -1), sync), encoder.take(encoder.button(KeyEvent.KEYCODE_DPAD_LEFT, true, 0)))
        assertEquals(listOf(Record(3, 0, 32767), sync), encoder.take(encoder.motion(PadAxes(x = 1f), 5)))
        assertEquals(listOf(Record(3, 0x10, 0), sync), encoder.take(encoder.button(KeyEvent.KEYCODE_DPAD_LEFT, false, 10)))
    }

    @Test
    fun digitalTriggersPullTheirAxisUntilAnAnalogOneIsSeen() {
        val encoder = PadEncoder()
        assertEquals(listOf(Record(3, 2, 255), sync), encoder.take(encoder.button(KeyEvent.KEYCODE_BUTTON_L2, true, 0)))
        assertEquals(listOf(Record(3, 2, 128), sync), encoder.take(encoder.motion(PadAxes(leftTrigger = 0.5f), 5)))
        assertEquals(0, encoder.button(KeyEvent.KEYCODE_BUTTON_L2, false, 10))
    }
}
