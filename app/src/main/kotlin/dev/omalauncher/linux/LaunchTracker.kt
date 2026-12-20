package dev.omalauncher.linux

import androidx.compose.runtime.mutableStateMapOf

class LaunchTracker {
    private val started = mutableStateMapOf<String, Long>()

    private var sequence = 0L

    fun launched(id: String): Long {
        val stamp = ++sequence
        started[id] = stamp
        return stamp
    }

    fun windowSeen(id: String) {
        started.remove(id)
    }

    fun expire(
        id: String,
        stamp: Long,
    ) {
        if (started[id] == stamp) started.remove(id)
    }

    fun opening(
        id: String,
        hasWindow: Boolean,
    ) = !hasWindow && id in started

    companion object {
        const val OPENING_MS = 10 * 60 * 1000L
    }
}
