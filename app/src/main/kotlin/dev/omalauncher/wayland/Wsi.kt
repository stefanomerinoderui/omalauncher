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
private const val CREATE_V2 = 5
private const val FLAG_MAILBOX = 1
private const val FLAG_X11 = 2
private const val WORD_OP = 1
private const val WORD_A = 2
private const val WORD_B = 3
private const val WORD_C = 4
private const val WORD_D = 5
private const val WORD_E = 6
private const val WORD_F = 7
private const val WORD_FENCE = 8
private const val WORD_MODIFIERS = 9
private const val MAX_MODIFIERS = 16
private const val SURFACE_WAIT_MS = 1000
private const val UNMAPPED_X11_WAIT_MS = 150
internal const val HIDDEN_FRAME_MS = 100L

internal fun awaitedId(words: IntArray): Long = (words[WORD_B].toLong() and 0xffffffffL) or (words[WORD_C].toLong() shl 32)

internal fun wsiIsX11(
    op: Int,
    flags: Int,
): Boolean = op == CREATE_V2 && (flags and FLAG_X11) != 0

internal fun wsiIsMailbox(
    op: Int,
    flags: Int,
): Boolean = if (op == CREATE_V2) (flags and FLAG_MAILBOX) != 0 else flags != 0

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
    private var externalAttachments = 0

    val external get() = externalAttachments > 0

    var shown: WsiFrame? = null
        private set

    val waiting get() = queue.isNotEmpty()

    fun attachExternal() {
        externalAttachments++
    }

    fun detachExternal() {
        if (externalAttachments > 0) externalAttachments--
    }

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
        externalAttachments = 0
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

internal fun advanceHidden(
    server: WaylandServer,
    surface: Surface,
): Boolean {
    if (server.toplevelOf(surface)?.renderer != null) return false
    val content = surface.wsi ?: return false
    content.advance()?.tellShown()
    return content.waiting
}

class WsiServer(
    private val server: WaylandServer,
    private val socketPath: String,
) {
    private val hidden by lazy { Handler(HandlerThread("wsi-hidden").apply { start() }.looper) }
    private val presenting = HashMap<Surface, Int>()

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
        val words = IntArray(10)
        val modifiers = LongArray(MAX_MODIFIERS)
        if (!Native.wsiReceive(fd, words, modifiers)) return Native.close(fd)
        val op = words[WORD_OP]
        if (op != CREATE && op != CREATE_V2) return Native.close(fd)
        val v2 = op == CREATE_V2
        val x11 = wsiIsX11(op, words[WORD_E])
        val mailbox = wsiIsMailbox(op, words[WORD_E])
        val surface = (if (x11) findX11(words[WORD_A]) else find(Native.peerPid(fd), words[WORD_A])) ?: return Native.close(fd)
        val width = words[WORD_B]
        val height = words[WORD_C]
        val ptr = Native.wsiCreate(fd, width, height, words[WORD_D], v2, words[WORD_F], modifiers, words[WORD_MODIFIERS])
        if (ptr == 0L) return Native.close(fd)
        if (x11) synchronized(server) { if (!surface.destroyed) surface.attachExternalWsi() }
        Log.i(TAG, "${width}x$height for ${if (x11) "x11 0x${Integer.toHexString(words[WORD_A])}" else "process ${Native.peerPid(fd)}"}, ${if (mailbox) "newest frame" else "every frame"}")
        val swapchain = WsiSwapchain(ptr, width, height, mailbox = mailbox)
        synchronized(server) { presenting.merge(surface, 1, Int::plus) }
        try {
            while (Native.wsiReceive(fd, words, modifiers)) {
                if (words[WORD_OP] == PRESENT) present(surface, WsiFrame(swapchain, words[WORD_A], words[WORD_FENCE], awaitedId(words)))
            }
        } finally {
            synchronized(server) {
                presenting.computeIfPresent(surface) { _, swapchains -> (swapchains - 1).takeIf { it > 0 } }
                if (x11) surface.detachExternalWsi()
            }
            swapchain.unref()
        }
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

    private fun findX11(windowId: Int): Surface? {
        for (attempt in 0 until SURFACE_WAIT_MS / 10) {
            val xw = server.xwayland
            xw?.surfaceOf(windowId)?.let { return it }
            if (attempt >= UNMAPPED_X11_WAIT_MS / 10 && xw?.isUnmapped(windowId) == true) break
            Thread.sleep(10)
        }
        Log.w(TAG, "no mapped x11 window 0x${Integer.toHexString(windowId)}")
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
            advanceWhileHidden(surface)
        }
    }

    fun rendererLeft(window: XdgToplevel) =
        synchronized(server) { presenting.keys.filter { server.toplevelOf(it) === window } }.forEach(::advanceWhileHidden)

    private fun advanceWhileHidden(surface: Surface) {
        hidden.postDelayed({ if (synchronized(server) { advanceHidden(server, surface) }) advanceWhileHidden(surface) }, HIDDEN_FRAME_MS)
    }
}
