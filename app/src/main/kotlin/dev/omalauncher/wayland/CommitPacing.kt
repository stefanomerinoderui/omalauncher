package dev.omalauncher.wayland

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import androidx.annotation.WorkerThread

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val NANOS_PER_MS = 1_000_000L

internal class CommitConstraints(
    val setsBarrier: Boolean = false,
    val waitsForBarrier: Boolean = false,
    val target: Long? = null,
)

internal class CommitGate {
    private var barrierSince: Long? = null

    val closed get() = barrierSince != null

    fun applied(
        constraints: CommitConstraints,
        now: Long,
    ) {
        if (constraints.setsBarrier) barrierSince = now
    }

    fun shown() {
        barrierSince = null
    }

    fun waitFor(
        constraints: CommitConstraints,
        now: Long,
        lead: Long,
    ): Long {
        val barrier = barrierSince?.takeIf { constraints.waitsForBarrier }?.let { it + UNSHOWN_NANOS - now } ?: 0
        val time = constraints.target?.let { it - lead - now } ?: 0
        return maxOf(barrier, time, 0)
    }

    private companion object {
        const val UNSHOWN_NANOS = HIDDEN_FRAME_MS * NANOS_PER_MS
    }
}

internal class CommitPacer(
    private val server: WaylandServer,
) {
    private val handler by lazy { Handler(HandlerThread("wl-paced", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper) }

    fun check(
        surface: Surface,
        afterNanos: Long = 0,
    ) {
        handler.removeCallbacksAndMessages(surface)
        handler.postDelayed({ applyHeld(surface) }, surface, (afterNanos + NANOS_PER_MS - 1) / NANOS_PER_MS)
    }

    @WorkerThread
    private fun applyHeld(surface: Surface) {
        val wait = surface.client.applyPaced { surface.applyHeld(System.nanoTime()) }
        synchronized(server) { surface.heldCopied() }
        if (wait != null) check(surface, wait)
    }
}

class FifoManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_fifo_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(FifoResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, ALREADY_EXISTS, "the surface already has a fifo object")
                client.register(FifoResource(client, newId, version, surface))
            }
        }
    }

    private companion object {
        const val ALREADY_EXISTS = 0
    }
}

class FifoResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_fifo_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 2) return destroy()
        if (surface.destroyed) return client.postError(id, SURFACE_DESTROYED, "the surface was destroyed")
        when (opcode) {
            0 -> surface.setBarrier()
            1 -> surface.waitForBarrier()
        }
    }

    private companion object {
        const val SURFACE_DESTROYED = 0
    }
}

class CommitTimingManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_commit_timing_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(CommitTimerResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, COMMIT_TIMER_EXISTS, "the surface already has a commit timer")
                client.register(CommitTimerResource(client, newId, version, surface))
            }
        }
    }

    private companion object {
        const val COMMIT_TIMER_EXISTS = 0
    }
}

class CommitTimerResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_commit_timer_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> setTimestamp(secondsHigh = args.uint(), secondsLow = args.uint(), nanos = args.uint())
            1 -> destroy()
        }
    }

    private fun setTimestamp(
        secondsHigh: Int,
        secondsLow: Int,
        nanos: Int,
    ) {
        val seconds = (secondsHigh.toLong() shl 32) or secondsLow.toUInt().toLong()
        when {
            surface.destroyed -> client.postError(id, SURFACE_DESTROYED, "the surface was destroyed")
            nanos !in 0 until NANOS_PER_SECOND.toInt() -> client.postError(id, INVALID_TIMESTAMP, "$nanos isn't a part of a second")
            !surface.showAt(seconds.coerceIn(0, Long.MAX_VALUE / NANOS_PER_SECOND - 1) * NANOS_PER_SECOND + nanos) ->
                client.postError(id, TIMESTAMP_EXISTS, "the next commit already has a time")
        }
    }

    private companion object {
        const val INVALID_TIMESTAMP = 0
        const val TIMESTAMP_EXISTS = 1
        const val SURFACE_DESTROYED = 2
    }
}
