package dev.omalauncher.wayland

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val TAG = "wsi"
private const val CREATE = 1
private const val PRESENT = 2
private const val WORD_OP = 1
private const val WORD_A = 2
private const val WORD_B = 3
private const val WORD_C = 4
private const val WORD_D = 5
private const val WORD_E = 6
private const val WORD_FENCE = 8
private const val SURFACE_WAIT_MS = 1000
private const val HIDDEN_FRAME_MS = 100L

internal fun awaitedId(words: IntArray): Long = (words[WORD_B].toLong() and 0xffffffffL) or (words[WORD_C].toLong() shl 32)

class WsiSwapchain(
    val ptr: Long,
    val width: Int,
    val height: Int,
    val mailbox: Boolean,
) {
    private val refs = AtomicInteger(1)

    fun ref() {
        refs.incrementAndGet()
    }

    fun unref() {
        if (refs.decrementAndGet() == 0) Native.wsiFree(ptr)
    }
}

class WsiFrame(
    val swapchain: WsiSwapchain,
    val index: Int,
    private var fence: Int,
    private var awaitedId: Long = 0,
) {
    var inPlane = false

    fun takeFence(): Int = fence.also { fence = -1 }

    fun tellShown() {
        if (awaitedId != 0L) Native.wsiShown(swapchain.ptr, awaitedId)
        awaitedId = 0
    }
}

class WsiContent {
    private val queue = ArrayDeque<WsiFrame>()

    var shown: WsiFrame? = null
        private set

    val waiting get() = queue.isNotEmpty()

    fun add(frame: WsiFrame) {
        if (frame.swapchain.mailbox) dropAll()
        frame.swapchain.ref()
        queue += frame
    }

    fun advance(): WsiFrame? {
        queue.removeFirstOrNull()?.let {
            shown?.let(::retire)
            shown = it
        }
        return shown
    }

    fun dropAll() {
        while (queue.isNotEmpty()) drop(queue.removeFirst())
    }

    fun close() {
        dropAll()
        shown?.let(::retire)
        shown = null
    }

    private fun drop(frame: WsiFrame) {
        frame.tellShown()
        Native.wsiRelease(frame.swapchain.ptr, frame.index, frame.takeFence())
        frame.swapchain.unref()
    }

    private fun retire(frame: WsiFrame) {
        frame.tellShown()
        if (!frame.inPlane) Native.wsiRelease(frame.swapchain.ptr, frame.index, frame.takeFence())
        frame.swapchain.unref()
    }
}

class WsiServer(
    private val server: WaylandServer,
    private val socketPath: String,
) {
    private val hidden by lazy { Handler(HandlerThread("wsi-hidden").apply { start() }.looper) }

    fun start() {
        val listener = Native.wsiListen(socketPath)
        if (listener < 0) {
            Log.w(TAG, "cannot listen on $socketPath")
            return
        }
        thread(name = "wsi-accept", isDaemon = true) {
            while (true) {
                val fd = Native.accept(listener)
                if (fd < 0) break
                thread(name = "wsi-$fd", isDaemon = true) { serve(fd) }
            }
        }
    }

    private fun serve(fd: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        val words = IntArray(9)
        if (!Native.wsiReceive(fd, words) || words[WORD_OP] != CREATE) return Native.close(fd)
        val surface = find(Native.peerPid(fd), words[WORD_A]) ?: return Native.close(fd)
        val width = words[WORD_B]
        val height = words[WORD_C]
        val ptr = Native.wsiCreate(fd, width, height, words[WORD_D])
        if (ptr == 0L) return Native.close(fd)
        Log.i(TAG, "${width}x$height for process ${Native.peerPid(fd)}, ${if (words[WORD_E] != 0) "newest frame" else "every frame"}")
        val swapchain = WsiSwapchain(ptr, width, height, mailbox = words[WORD_E] != 0)
        while (Native.wsiReceive(fd, words)) {
            if (words[WORD_OP] == PRESENT) present(surface, WsiFrame(swapchain, words[WORD_A], words[WORD_FENCE], awaitedId(words)))
        }
        swapchain.unref()
    }

    private fun find(
        pid: Int,
        id: Int,
    ): Surface? {
        repeat(SURFACE_WAIT_MS / 10) {
            synchronized(server) { server.clients.firstOrNull { it.pid == pid }?.get<Surface>(id) }?.let { return it }
            Thread.sleep(10)
        }
        Log.w(TAG, "no surface $id of process $pid")
        return null
    }

    private fun present(
        surface: Surface,
        frame: WsiFrame,
    ) {
        val renderer =
            synchronized(server) {
                if (surface.destroyed) return Native.wsiRelease(frame.swapchain.ptr, frame.index, frame.takeFence())
                surface.presented(frame)
                server.toplevelOf(surface)?.also { it.drew() }?.renderer
            }
        if (renderer != null) {
            renderer.requestFrame()
        } else {
            hidden.postDelayed({ synchronized(server) { surface.wsi?.advance()?.tellShown() } }, HIDDEN_FRAME_MS)
        }
    }
}
