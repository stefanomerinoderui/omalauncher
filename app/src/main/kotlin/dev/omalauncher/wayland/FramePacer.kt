package dev.omalauncher.wayland

import kotlin.math.abs

internal class FramePacer(
    rate: Int = 60,
) {
    var interval = 1_000_000_000L / rate
        private set

    var rate = rate
        set(value) {
            field = value
            interval = 1_000_000_000L / value
        }
    private var due = Long.MIN_VALUE / 2

    fun draws(
        vsync: Long,
        period: Long,
    ): Boolean {
        val early = due - vsync
        if (early > period / 2) return false
        due = if (early < -period || abs(early) <= period / 8) vsync + interval else due + interval
        return true
    }
}
