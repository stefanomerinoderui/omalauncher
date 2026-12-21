package dev.omalauncher.wayland

import kotlin.math.ceil
import kotlin.math.floor

data class SourceRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    fun scaled(factor: Int) = SourceRect(x * factor, y * factor, width * factor, height * factor)

    fun within(
        bufferWidth: Int,
        bufferHeight: Int,
    ): SourceRect? {
        val left = x.coerceIn(0f, bufferWidth.toFloat())
        val top = y.coerceIn(0f, bufferHeight.toFloat())
        val right = (x + width).coerceIn(left, bufferWidth.toFloat())
        val bottom = (y + height).coerceIn(top, bufferHeight.toFloat())
        return if (right > left && bottom > top) SourceRect(left, top, right - left, bottom - top) else null
    }
}

internal fun damageInBuffer(
    surfaceDamage: List<IntArray>,
    bufferDamage: List<IntArray>,
    bufferWidth: Int,
    bufferHeight: Int,
    scale: Int,
    source: SourceRect?,
    destination: Pair<Int, Int>?,
): List<IntArray> {
    val src = source ?: SourceRect(0f, 0f, bufferWidth.toFloat() / scale, bufferHeight.toFloat() / scale)
    val dstWidth = destination?.first?.toDouble() ?: src.width.toDouble()
    val dstHeight = destination?.second?.toDouble() ?: src.height.toDouble()
    val perX = src.width / dstWidth
    val perY = src.height / dstHeight
    val out = ArrayList<IntArray>(surfaceDamage.size + bufferDamage.size)

    fun add(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
    ) {
        val x = floor(left).coerceIn(0.0, bufferWidth.toDouble()).toInt()
        val y = floor(top).coerceIn(0.0, bufferHeight.toDouble()).toInt()
        val r = ceil(right).coerceIn(x.toDouble(), bufferWidth.toDouble()).toInt()
        val b = ceil(bottom).coerceIn(y.toDouble(), bufferHeight.toDouble()).toInt()
        if (r > x && b > y) out += intArrayOf(x, y, r - x, b - y)
    }

    for (d in bufferDamage) add(d[0].toDouble(), d[1].toDouble(), d[0].toDouble() + d[2], d[1].toDouble() + d[3])
    for (d in surfaceDamage) {
        add(
            (src.x + d[0] * perX) * scale,
            (src.y + d[1] * perY) * scale,
            (src.x + (d[0].toDouble() + d[2]) * perX) * scale,
            (src.y + (d[1].toDouble() + d[3]) * perY) * scale,
        )
    }
    return out
}
