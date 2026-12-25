package dev.omalauncher.ui

import kotlin.math.sign

internal class WheelSteps {
    private var rest = 0f

    fun add(notches: Float): Int {
        if (notches == 0f) return 0
        if (notches.sign != rest.sign) rest = 0f
        rest += notches
        val steps = (rest + rest.sign * ROUNDING).toInt()
        rest -= steps
        return steps
    }

    private companion object {
        const val ROUNDING = 0.001f
    }
}
