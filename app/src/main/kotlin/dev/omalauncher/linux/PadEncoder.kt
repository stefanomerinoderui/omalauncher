package dev.omalauncher.linux

import android.view.KeyEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

data class PadAxes(
    val x: Float = 0f,
    val y: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val hatX: Float = 0f,
    val hatY: Float = 0f,
)

class PadEncoder {
    private val last = IntArray(AXIS_CODES.size)
    private val now = IntArray(AXIS_CODES.size)
    private val pressed = HashSet<Int>()
    private val heldKeys = HashSet<Int>()
    private var analogHat = false
    private var analogTriggers = false
    private val buffer = ByteBuffer.allocate(MAX_RECORDS * RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    private var millis = 0L

    val bytes: ByteArray get() = buffer.array()

    fun button(
        keyCode: Int,
        down: Boolean,
        millis: Long,
    ): Int {
        start(millis)
        val code = buttonCode(keyCode)
        if (code != null) {
            if (down != (code in pressed)) {
                if (down) pressed += code else pressed -= code
                add(EV_KEY, code, if (down) 1 else 0)
            }
        } else {
            digital(keyCode, down)
        }
        return finish()
    }

    fun motion(
        axes: PadAxes,
        millis: Long,
    ): Int {
        start(millis)
        if (axes.hatX != 0f || axes.hatY != 0f) analogHat = true
        if (axes.leftTrigger > 0f || axes.rightTrigger > 0f) analogTriggers = true
        now[X] = stick(axes.x)
        now[Y] = stick(axes.y)
        now[RX] = stick(axes.rx)
        now[RY] = stick(axes.ry)
        now[LEFT_TRIGGER] = if (analogTriggers) trigger(axes.leftTrigger) else last[LEFT_TRIGGER]
        now[RIGHT_TRIGGER] = if (analogTriggers) trigger(axes.rightTrigger) else last[RIGHT_TRIGGER]
        now[HAT_X] = if (analogHat) axes.hatX.roundToInt().coerceIn(-1, 1) else last[HAT_X]
        now[HAT_Y] = if (analogHat) axes.hatY.roundToInt().coerceIn(-1, 1) else last[HAT_Y]
        for (i in now.indices) set(i, now[i])
        return finish()
    }

    fun neutral(millis: Long): Int {
        start(millis)
        for (code in pressed) add(EV_KEY, code, 0)
        pressed.clear()
        for (i in last.indices) set(i, 0)
        heldKeys.clear()
        analogHat = false
        analogTriggers = false
        return finish()
    }

    private fun digital(
        keyCode: Int,
        down: Boolean,
    ) {
        if (down) heldKeys += keyCode else heldKeys -= keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (!analogHat) set(HAT_X, direction(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT))
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                if (!analogHat) set(HAT_Y, direction(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            KeyEvent.KEYCODE_BUTTON_L2 -> if (!analogTriggers) set(LEFT_TRIGGER, if (down) TRIGGER_MAX else 0)
            KeyEvent.KEYCODE_BUTTON_R2 -> if (!analogTriggers) set(RIGHT_TRIGGER, if (down) TRIGGER_MAX else 0)
        }
    }

    private fun direction(
        negative: Int,
        positive: Int,
    ) = (if (positive in heldKeys) 1 else 0) - (if (negative in heldKeys) 1 else 0)

    private fun set(
        axis: Int,
        value: Int,
    ) {
        if (last[axis] == value) return
        last[axis] = value
        add(EV_ABS, AXIS_CODES[axis], value)
    }

    private fun stick(value: Float): Int {
        if (abs(value) < DEADZONE) return 0
        return (value.coerceIn(-1f, 1f) * if (value < 0) 32768f else 32767f).roundToInt()
    }

    private fun trigger(value: Float) = (value.coerceIn(0f, 1f) * TRIGGER_MAX).roundToInt()

    private fun start(millis: Long) {
        this.millis = millis
        buffer.clear()
    }

    private fun add(
        type: Int,
        code: Int,
        value: Int,
    ) {
        buffer.putLong(millis / 1000)
        buffer.putLong(millis % 1000 * 1000)
        buffer.putShort(type.toShort())
        buffer.putShort(code.toShort())
        buffer.putInt(value)
    }

    private fun finish(): Int {
        if (buffer.position() > 0) add(EV_SYN, SYN_REPORT, 0)
        return buffer.position()
    }

    companion object {
        const val RECORD_SIZE = 24
        private const val MAX_RECORDS = 32
        private const val DEADZONE = 0.03f
        private const val TRIGGER_MAX = 255
        private const val X = 0
        private const val Y = 1
        private const val LEFT_TRIGGER = 2
        private const val RX = 3
        private const val RY = 4
        private const val RIGHT_TRIGGER = 5
        private const val HAT_X = 6
        private const val HAT_Y = 7

        const val EV_SYN = 0
        const val EV_KEY = 1
        const val EV_ABS = 3
        private const val SYN_REPORT = 0

        val AXIS_CODES = intArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x10, 0x11)

        fun buttonCode(keyCode: Int): Int? =
            when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> 0x130
                KeyEvent.KEYCODE_BUTTON_B -> 0x131
                KeyEvent.KEYCODE_BUTTON_X -> 0x133
                KeyEvent.KEYCODE_BUTTON_Y -> 0x134
                KeyEvent.KEYCODE_BUTTON_L1 -> 0x136
                KeyEvent.KEYCODE_BUTTON_R1 -> 0x137
                KeyEvent.KEYCODE_BUTTON_SELECT -> 0x13a
                KeyEvent.KEYCODE_BUTTON_START -> 0x13b
                KeyEvent.KEYCODE_BUTTON_MODE -> 0x13c
                KeyEvent.KEYCODE_BUTTON_THUMBL -> 0x13d
                KeyEvent.KEYCODE_BUTTON_THUMBR -> 0x13e
                else -> null
            }
    }
}
