package dev.omalauncher.linux

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

class GamepadBridge(
    private val streams: PadStreams,
) {
    private val encoder = PadEncoder()

    fun key(event: KeyEvent): Boolean {
        if (!streams.active || !isPad(event.source)) return false
        if (event.keyCode in DPAD_KEYS) return true
        if (PadEncoder.buttonCode(event.keyCode) == null) return event.keyCode in TRIGGER_KEYS
        if (event.repeatCount > 0) return true
        streams.send(encoder.button(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.eventTime))
        return true
    }

    fun motion(event: MotionEvent): Boolean {
        if (!streams.active || !isPad(event.source) || event.action != MotionEvent.ACTION_MOVE) return false
        streams.send(encoder.motion(axes(event), event.eventTime))
        return true
    }

    fun release(millis: Long) = streams.send(encoder.neutral(millis))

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
        val DPAD_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        val TRIGGER_KEYS = setOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2)
    }
}
