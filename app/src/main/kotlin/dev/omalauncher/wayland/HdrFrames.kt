package dev.omalauncher.wayland

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData

private const val WANTED = "hdr_frames"
private const val COMMON_PEAK_NITS = 500

internal fun peakNits(told: Float): Int = if (told > 0) told.toInt() else COMMON_PEAK_NITS

internal fun showsHdr10(types: IntArray): Boolean = Display.HdrCapabilities.HDR_TYPE_HDR10 in types

class HdrFrames(
    context: Context,
) {
    private val prefs = LauncherData.prefs(context)

    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    val supported: Boolean = display != null && showsHdr10(hdrTypes(display))

    private val peak = peakNits(display?.hdrCapabilities?.desiredMaxLuminance ?: 0f)

    val peakNits: Int? get() = peak.takeIf { on }

    var on by mutableStateOf(supported && prefs.getBoolean(WANTED, false))
        private set

    @MainThread
    fun change(wanted: Boolean) {
        prefs.edit { putBoolean(WANTED, wanted) }
        on = supported && wanted
    }
}

private fun hdrTypes(display: Display): IntArray {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return display.mode.supportedHdrTypes
    @Suppress("DEPRECATION")
    return display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
}
