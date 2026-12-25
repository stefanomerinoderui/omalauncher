package dev.omalauncher.linux

import android.app.ActivityOptions
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import dev.omalauncher.wayland.Size
import kotlin.math.roundToInt

object FloatingWindows {
    /** Android's developer options turn freeform windows on without adding the feature. */
    fun supported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            runCatching { Settings.Global.getInt(context.contentResolver, "enable_freeform_support", 0) }.getOrDefault(0) != 0

    /** Android 14+ opens a phone's window full screen for its bounds alone; the mode has no public setter. */
    fun addTo(
        options: Bundle,
        bounds: Rect,
    ) {
        options.putAll(ActivityOptions.makeBasic().setLaunchBounds(bounds).toBundle())
        options.putInt("android.activity.windowingMode", WINDOWING_MODE_FREEFORM)
    }

    fun bounds(
        content: Size,
        screen: Size,
        density: Float,
    ): Rect {
        val (left, top, width, height) = floatingPlace(content, screen, (CAPTION_DP * density).roundToInt())
        return Rect(left, top, left + width, top + height)
    }

    private const val WINDOWING_MODE_FREEFORM = 5
    private const val CAPTION_DP = 42
}

internal data class Place(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

internal fun floatingPlace(
    content: Size,
    screen: Size,
    caption: Int,
): Place {
    val width = content.width.coerceIn(screen.width / LEAST_PART, screen.width * MOST_PERCENT / 100)
    val height = (content.height + caption).coerceIn(screen.height / LEAST_PART, screen.height * MOST_PERCENT / 100)
    return Place((screen.width - width) / 2, (screen.height - height) / 2, width, height)
}

private const val LEAST_PART = 5
private const val MOST_PERCENT = 90
