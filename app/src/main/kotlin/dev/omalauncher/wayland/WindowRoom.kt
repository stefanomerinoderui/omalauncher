package dev.omalauncher.wayland

import kotlin.math.ceil

data class Size(
    val width: Int,
    val height: Int,
)

internal fun roomFor(
    view: Size,
    minimum: Size?,
): Size {
    if (minimum == null || view.width <= 0 || view.height <= 0) return view
    val grow = maxOf(1f, minimum.width.toFloat() / view.width, minimum.height.toFloat() / view.height).coerceAtMost(MAX_GROWTH)
    return Size(
        ceil(view.width * grow).toInt().coerceAtLeast(minimum.width),
        ceil(view.height * grow).toInt().coerceAtLeast(minimum.height),
    )
}

internal fun OutputInfo.holding(room: Size): OutputInfo {
    val grow = maxOf(1f, room.width.toFloat() / widthPx, room.height.toFloat() / heightPx)
    if (grow == 1f) return this
    return copy(
        widthPx = ceil(widthPx * grow).toInt(),
        heightPx = ceil(heightPx * grow).toInt(),
        physicalWidthMm = (physicalWidthMm * grow).toInt(),
        physicalHeightMm = (physicalHeightMm * grow).toInt(),
    )
}

private const val MAX_GROWTH = 1.6f
