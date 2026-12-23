package dev.omalauncher.linux

import android.content.Context
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.R
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.system.cancelNotification
import dev.omalauncher.system.postNotification
import dev.omalauncher.wayland.XdgToplevel

class ProgramAlerts(
    private val context: Context,
) {
    private val prefs = LauncherData.prefs(context)

    private val hung = HashMap<XdgToplevel, Int>()

    var on by mutableStateOf(prefs.getBoolean(ON, true))
        private set

    fun change(on: Boolean) {
        this.on = on
        prefs.edit { putBoolean(ON, on) }
    }

    @MainThread
    fun report(
        name: String,
        problem: ProgramProblem,
    ) {
        Log.w(TAG, "$problem")
        if (!on) return
        when (problem) {
            is ProgramProblem.Stopped -> post(context.getString(R.string.linux_alert_stopped, name), problem.signal)
            is ProgramProblem.NotStarted -> post(context.getString(R.string.linux_alert_not_started, name), context.getString(R.string.linux_alert_exit_code, problem.code))
            ProgramProblem.WindowsCrash -> post(context.getString(R.string.linux_alert_windows_crash, name), null)
        }
    }

    @MainThread
    fun hung(
        window: XdgToplevel,
        name: String,
    ) {
        Log.w(TAG, "a window stopped responding")
        post(context.getString(R.string.linux_alert_hung, name), null)?.let { hung[window] = it }
    }

    @MainThread
    fun recovered(window: XdgToplevel) {
        Log.i(TAG, "a window responds again, or closed")
        hung.remove(window)?.let { context.cancelNotification(CHANNEL, it) }
    }

    private fun post(
        title: String,
        text: String?,
    ) = context.postNotification(CHANNEL, context.getString(R.string.linux_alert_channel), title, text)

    private companion object {
        const val TAG = "alerts"
        const val ON = "program_alerts"
        const val CHANNEL = "linux-problems"
    }
}
