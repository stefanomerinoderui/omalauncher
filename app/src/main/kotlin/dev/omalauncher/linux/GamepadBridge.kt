package dev.omalauncher.linux

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class GamepadBridge(
    private val streams: PadStreams,
    private val rumble: PadRumble,
) {
    private val encoder = PadEncoder()
    private var lastDevice: Int? = null
    private var sticks = PadAxes()

    var controllerUsed by mutableStateOf(false)
        private set

    fun key(event: KeyEvent): Boolean {
        if (!streams.active || !isPad(event.source)) return false
        if (PadEncoder.buttonCode(event.keyCode) == null && event.keyCode !in DIGITAL_KEYS) return false
        if (event.repeatCount > 0) return true
        follow(event.deviceId, event.eventTime)
        controllerUsed = true
        send(encoder.button(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.eventTime))
        return true
    }

    fun motion(event: MotionEvent): Boolean {
        if (!streams.active || !isPad(event.source) || event.action != MotionEvent.ACTION_MOVE) return false
        follow(event.deviceId, event.eventTime)
        val moved = encoder.motion(axes(event), event.eventTime)
        if (moved > 0) controllerUsed = true
        send(moved)
        return true
    }

    fun screenTouched() {
        controllerUsed = false
    }

    fun screenButton(
        keyCode: Int,
        down: Boolean,
    ) {
        val millis = SystemClock.uptimeMillis()
        follow(null, millis)
        send(encoder.button(keyCode, down, millis))
    }

    fun leftStick(
        x: Float,
        y: Float,
    ) = moveSticks { copy(x = x, y = y) }

    fun rightStick(
        x: Float,
        y: Float,
    ) = moveSticks { copy(rx = x, ry = y) }

    private fun moveSticks(change: PadAxes.() -> PadAxes) {
        val millis = SystemClock.uptimeMillis()
        follow(null, millis)
        sticks = sticks.change()
        send(encoder.motion(sticks, millis))
    }

    fun releaseScreen() {
        if (lastDevice == null) release(SystemClock.uptimeMillis())
    }

    fun release(millis: Long) {
        sticks = PadAxes()
        send(encoder.neutral(millis))
    }

    private fun follow(
        deviceId: Int?,
        millis: Long,
    ) {
        if (deviceId == lastDevice) return
        release(millis)
        lastDevice = deviceId
        rumble.deviceId = deviceId
    }

    private fun send(length: Int) = streams.send(encoder.bytes, length)

    private fun axes(e: MotionEvent) =
        PadAxes(
            x = e.getAxisValue(MotionEvent.AXIS_X),
            y = e.getAxisValue(MotionEvent.AXIS_Y),
            rx = e.getAxisValue(MotionEvent.AXIS_Z),
            ry = e.getAxisValue(MotionEvent.AXIS_RZ),
            leftTrigger = maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)),
            rightTrigger = maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)),
            hatX = e.getAxisValue(MotionEvent.AXIS_HAT_X),
            hatY = e.getAxisValue(MotionEvent.AXIS_HAT_Y),
        )

    private fun isPad(source: Int) = source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

    private companion object {
        val DIGITAL_KEYS =
            setOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_BUTTON_L2,
                KeyEvent.KEYCODE_BUTTON_R2,
            )
    }
}
