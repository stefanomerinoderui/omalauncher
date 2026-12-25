package dev.omalauncher.ui

internal class TapClicks(
    private val now: () -> Long,
    private val later: (millis: Long, action: () -> Unit) -> Unit,
    private val button: (code: Int, pressed: Boolean) -> Unit,
) {
    private enum class Step(
        val millis: Long,
        val frames: Int,
        val atMost: Long,
    ) {
        SETTLE(millis = 25, frames = 1, atMost = 100),
        HOLD(millis = 70, frames = 2, atMost = 250),
    }

    private class Click(
        val code: Int,
        val drawing: Boolean,
        var step: Step = Step.SETTLE,
    )

    private var window: Any? = null
    private var since = 0L
    private var drawn = 0
    private var click: Click? = null

    fun moved(window: Any) {
        finish()
        this.window = window
        restart()
    }

    fun drew(window: Any) {
        if (window !== this.window) return
        drawn++
        advance()
    }

    fun click(
        code: Int,
        drawing: Boolean,
    ) {
        finish()
        click = Click(code, drawing)
        checkLater(Step.SETTLE)
        advance()
    }

    fun finish() {
        val ended = click ?: return
        click = null
        if (ended.step == Step.SETTLE) button(ended.code, true)
        button(ended.code, false)
    }

    private fun advance() {
        val current = click ?: return
        val step = current.step
        val waited = now() - since
        val seen = waited >= step.millis && (!current.drawing || drawn >= step.frames)
        if (!seen && waited < step.atMost) return
        if (step == Step.HOLD) return finish()
        button(current.code, true)
        current.step = Step.HOLD
        restart()
        checkLater(Step.HOLD)
    }

    private fun restart() {
        since = now()
        drawn = 0
    }

    private fun checkLater(step: Step) {
        val waited = now() - since
        for (limit in longArrayOf(step.millis, step.atMost)) {
            if (limit > waited) later(limit - waited, ::advance)
        }
    }
}
