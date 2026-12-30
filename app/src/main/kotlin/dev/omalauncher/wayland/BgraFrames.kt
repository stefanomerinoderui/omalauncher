package dev.omalauncher.wayland

import android.content.Context
import android.os.Build
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData

private const val WANTED = "bgra_frames"
private const val CHECKED_BUILD = "bgra_frames_checked_build"

/** Android 16's SurfaceFlinger can abort when it draws a BGRA buffer with OpenGL, which restarts the whole Android UI. */
internal fun bgraNeedsCheck(sdk: Int): Boolean = sdk == Build.VERSION_CODES.BAKLAVA

internal fun bgraAllowed(
    wanted: Boolean,
    checkedBuild: String?,
    build: String,
    sdk: Int,
): Boolean = wanted && (!bgraNeedsCheck(sdk) || checkedBuild == build)

class BgraFrames(
    context: Context,
) {
    private val prefs = LauncherData.prefs(context)

    var on by mutableStateOf(
        bgraAllowed(prefs.getBoolean(WANTED, true), prefs.getString(CHECKED_BUILD, null), Build.FINGERPRINT, Build.VERSION.SDK_INT),
    )
        private set

    var refusal by mutableStateOf<BgraCheck?>(null)
        private set

    @MainThread
    suspend fun turnOn(check: suspend () -> BgraCheck) {
        val result = if (bgraNeedsCheck(Build.VERSION.SDK_INT)) check() else BgraCheck.Works
        refusal = result.takeIf { it != BgraCheck.Works }
        if (result != BgraCheck.Works) return
        prefs.edit {
            putBoolean(WANTED, true)
            putString(CHECKED_BUILD, Build.FINGERPRINT)
        }
        on = true
    }

    @MainThread
    fun turnOff() {
        prefs.edit { putBoolean(WANTED, false) }
        on = false
    }
}
