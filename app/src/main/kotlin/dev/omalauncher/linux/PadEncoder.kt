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
    private val pressed = HashSet<Int>()

    fun button(
        keyCode: Int,
        down: Boolean,
        millis: Long,
    ): ByteArray {
        val code = buttonCode(keyCode) ?: return ByteArray(0)
        if (down == (code in pressed)) return ByteArray(0)
        if (down) pressed += code else pressed -= code
        return Records(millis).apply {
            add(EV_KEY, code, if (down) 1 else 0)
            sync()
        }.bytes()
    }

    fun motion(
        axes: PadAxes,
        millis: Long,
    ): ByteArray {
        val now = values(axes)
        val records = Records(millis)
        for (i in now.indices) {
            if (now[i] == last[i]) continue
            last[i] = now[i]
            records.add(EV_ABS, AXIS_CODES[i], now[i])
        }
        if (records.isEmpty()) return ByteArray(0)
        records.sync()
        return records.bytes()
    }

    fun neutral(millis: Long): ByteArray {
        val records = Records(millis)
        for (code in pressed) records.add(EV_KEY, code, 0)
        pressed.clear()
        for (i in last.indices) {
            if (last[i] == 0) continue
            last[i] = 0
            records.add(EV_ABS, AXIS_CODES[i], 0)
        }
        if (records.isEmpty()) return ByteArray(0)
        records.sync()
        return records.bytes()
    }

    private fun values(a: PadAxes) =
        intArrayOf(
            stick(a.x),
            stick(a.y),
            trigger(a.leftTrigger),
            stick(a.rx),
            stick(a.ry),
            trigger(a.rightTrigger),
            a.hatX.roundToInt().coerceIn(-1, 1),
            a.hatY.roundToInt().coerceIn(-1, 1),
        )

    private fun stick(value: Float): Int {
        if (abs(value) < DEADZONE) return 0
        return (value.coerceIn(-1f, 1f) * if (value < 0) 32768f else 32767f).roundToInt()
    }

    private fun trigger(value: Float) = (value.coerceIn(0f, 1f) * 255f).roundToInt()

    private class Records(
        private val millis: Long,
    ) {
        private val buffer = ByteBuffer.allocate(MAX_RECORDS * RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)

        fun isEmpty() = buffer.position() == 0

        fun add(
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

        fun sync() = add(EV_SYN, SYN_REPORT, 0)

        fun bytes() = buffer.array().copyOf(buffer.position())
    }

    companion object {
        const val RECORD_SIZE = 24
        private const val MAX_RECORDS = 32
        private const val DEADZONE = 0.03f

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
