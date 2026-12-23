package dev.omalauncher.wayland

import androidx.annotation.MainThread

interface Pingable {
    val awaitingPong: Boolean

    fun ping()
}

class HungWindows<W : Pingable>(
    private val onHung: (W) -> Unit,
    private val onRecovered: (W) -> Unit,
) {
    private val missed = HashMap<W, Int>()

    @MainThread
    fun check(
        open: List<W>,
        showing: (W) -> Boolean,
    ) {
        (missed.keys - open.toSet()).forEach(::answered)
        for (window in open) {
            if (!window.awaitingPong) {
                answered(window)
                if (showing(window)) window.ping()
            } else if (showing(window)) {
                missed(window)
            }
        }
    }

    private fun missed(window: W) {
        val count = (missed[window] ?: 0) + 1
        missed[window] = count
        if (count == LIMIT) onHung(window)
    }

    private fun answered(window: W) {
        if ((missed.remove(window) ?: 0) >= LIMIT) onRecovered(window)
    }

    companion object {
        const val CHECK_EVERY_MS = 5_000L
        const val LIMIT = 6
    }
}
