package dev.omalauncher.wayland

import kotlin.concurrent.thread

private const val CLOCK_MONOTONIC = 1

class PresentationResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_presentation"

    init {
        send(event(0).uint(CLOCK_MONOTONIC))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val surface = client.get<Surface>(args.obj())
                val feedback = Feedback(client, args.newId())
                surface?.addFeedback(feedback) ?: feedback.discarded()
            }
        }
    }
}

class Feedback(
    private val client: Client,
    private val id: Int,
) {
    fun discarded() {
        client.send(Event(id, 2))
        client.send(Event(1, 1).uint(id))
    }

    fun presented(
        at: Long,
        period: Long,
        vsync: Long,
        flags: Int,
    ) {
        client.server.outputsOf(client).forEach { client.send(Event(id, 0).obj(it.id)) }
        val seconds = at / 1_000_000_000
        client.send(
            Event(id, 1)
                .uint((seconds ushr 32).toInt())
                .uint(seconds.toInt())
                .uint((at % 1_000_000_000).toInt())
                .uint(period.toInt())
                .uint((vsync ushr 32).toInt())
                .uint(vsync.toInt())
                .uint(flags),
        )
        client.send(Event(1, 1).uint(id))
    }
}

internal class FeedbackQueue {
    private class Waiting(
        val feedback: Feedback,
        var frame: WsiFrame?,
        val frameExpectedUntil: Long,
    )

    private val waiting = ArrayList<Waiting>()
    private var claimed: WsiFrame? = null
    private var frameExpectedUntil = Long.MIN_VALUE

    val isEmpty get() = waiting.isEmpty()

    fun contentReplaced() {
        waiting.forEach { it.feedback.discarded() }
        waiting.clear()
    }

    fun committed(
        feedback: List<Feedback>,
        newest: WsiFrame?,
        now: Long,
    ) {
        val ahead = newest != null && newest === claimed
        frameExpectedUntil = if (ahead) now + COMMIT_LEAD_NANOS else Long.MIN_VALUE
        claimed = newest
        feedback.mapTo(waiting) { Waiting(it, newest.takeUnless { ahead }, frameExpectedUntil) }
    }

    fun frameArrived(
        frame: WsiFrame,
        now: Long,
    ) {
        if (now >= frameExpectedUntil) return
        waiting.forEach { if (it.frame == null) it.frame = frame }
        claimed = frame
        frameExpectedUntil = Long.MIN_VALUE
    }

    fun takeShown(
        content: WsiContent?,
        now: Long,
    ): List<Feedback> {
        if (waiting.isEmpty()) return emptyList()
        val (due, later) = waiting.partition { w -> w.frame?.let { content?.isQueued(it) != true } ?: (now >= w.frameExpectedUntil) }
        waiting.clear()
        waiting += later
        val (dropped, shown) = due.partition { it.frame?.dropped == true }
        dropped.forEach { it.feedback.discarded() }
        val (replaced, current) = shown.partition { it.frame !== content?.shown && it.frame?.presentation != null }
        replaced.forEach { it.frame?.presentation?.add(listOf(it.feedback)) }
        return current.map { it.feedback }
    }

    private companion object {
        const val COMMIT_LEAD_NANOS = 4_000_000L
    }
}

internal fun presentationAfter(
    posted: Long,
    deadline: Long,
    present: Long,
    period: Long,
): Long = present - Math.floorDiv(deadline - posted, period) * period

internal class VsyncCounter {
    private var count = 0L
    private var last = 0L

    fun at(
        time: Long,
        period: Long,
    ): Long {
        val passed = if (last == 0L) time / period else Math.floorDiv(time - last + period / 2, period)
        if (last == 0L || passed > 0) {
            count += passed
            last = time
        }
        return count
    }
}

internal class MeasuredPresentation(
    val period: Long,
    val posted: Long,
    private val answer: (List<Feedback>, at: Long, period: Long, measured: Boolean) -> Unit,
) {
    private class Result(
        val at: Long,
        val measured: Boolean,
    )

    private val waiting = ArrayList<Feedback>()
    private var result: Result? = null
    private var neverShown = false

    fun add(feedback: List<Feedback>) {
        val known = result
        when {
            neverShown -> feedback.forEach { it.discarded() }
            known != null -> answer(feedback, known.at, period, known.measured)
            else -> waiting += feedback
        }
    }

    fun shown(
        at: Long,
        measured: Boolean,
    ) {
        result = Result(at, measured)
        answer(waiting, at, period, measured)
        waiting.clear()
    }

    fun notShown() {
        neverShown = true
        waiting.forEach { it.discarded() }
        waiting.clear()
    }
}

internal class PresentationTimes(
    private val server: WaylandServer,
) {
    private val vsyncs = VsyncCounter()
    private val awaited = HashMap<Long, MeasuredPresentation>()
    private var lastToken = 0L
    private var delay = TYPICAL_DELAY_NANOS
    private var lastPeriod = 0L

    val lead get() = delay + lastPeriod / 2

    fun showed(
        posted: Long,
        at: Long,
        period: Long,
    ) = synchronized(server) {
        delay += ((at - posted).coerceIn(0, LONGEST_DELAY_NANOS) - delay) / 8
        lastPeriod = period
    }

    fun answer(
        feedback: List<Feedback>,
        at: Long,
        period: Long,
        measured: Boolean,
    ) = synchronized(server) {
        val vsync = vsyncs.at(at, period)
        feedback.forEach { it.presented(at, period, vsync, if (measured) VSYNC or HARDWARE_CLOCK or HARDWARE_COMPLETION else VSYNC) }
    }

    fun measure(period: Long): Pair<Long, MeasuredPresentation> =
        synchronized(server) {
            if (lastToken == 0L) thread(name = "wl-presented", isDaemon = true) { readMeasured() }
            val presentation = MeasuredPresentation(period, System.nanoTime(), ::answer)
            awaited[++lastToken] = presentation
            lastToken to presentation
        }

    fun add(
        presentation: MeasuredPresentation,
        feedback: List<Feedback>,
    ) = synchronized(server) { presentation.add(feedback) }

    fun notShown(token: Long) = synchronized(server) { awaited.remove(token)?.notShown() }

    private fun readMeasured() {
        val out = LongArray(3)
        while (Native.nextPresented(out)) {
            val (token, at, outcome) = out
            synchronized(server) {
                if (outcome == NOT_SHOWN) {
                    notShown(token)
                } else {
                    awaited.remove(token)?.let {
                        showed(it.posted, at, it.period)
                        it.shown(at, measured = outcome == MEASURED)
                    }
                }
            }
        }
    }

    private companion object {
        const val TYPICAL_DELAY_NANOS = 33_000_000L
        const val LONGEST_DELAY_NANOS = 100_000_000L
        const val NOT_SHOWN = -1L
        const val MEASURED = 1L
        const val VSYNC = 1
        const val HARDWARE_CLOCK = 2
        const val HARDWARE_COMPLETION = 4
    }
}
