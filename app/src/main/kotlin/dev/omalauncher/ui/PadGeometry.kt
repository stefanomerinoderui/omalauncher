package dev.omalauncher.ui

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class StickPosition(
    val x: Float = 0f,
    val y: Float = 0f,
)

internal fun stickPosition(
    dx: Float,
    dy: Float,
    reach: Float,
): StickPosition {
    val distance = hypot(dx, dy).coerceAtLeast(reach)
    return if (distance > 0f) StickPosition(dx / distance, dy / distance) else StickPosition()
}

internal data class ButtonCross<T>(
    val left: T,
    val up: T,
    val right: T,
    val down: T,
) {
    private val clockwise = listOf(listOf(right), listOf(right, down), listOf(down), listOf(left, down), listOf(left), listOf(left, up), listOf(up), listOf(right, up))

    fun at(
        dx: Float,
        dy: Float,
        radius: Float,
    ): Set<T> {
        if (hypot(dx, dy) < radius * CENTER) return emptySet()
        val eighth = (atan2(dy, dx) / (PI / 4)).roundToInt().mod(clockwise.size)
        return clockwise[eighth].toSet()
    }

    private companion object {
        const val CENTER = 0.2f
    }
}
