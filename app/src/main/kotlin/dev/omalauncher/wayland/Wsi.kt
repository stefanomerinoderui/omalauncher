package dev.omalauncher.wayland

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.ceil

private const val TAG = "wsi"
private const val CREATE = 1
private const val PRESENT = 2
private const val CREATE_V2 = 5
private const val QUERY = 6
private const val HDR_METADATA = 7
private const val SHOWS_TEN_BITS = 1
private const val SHOWS_HDR10 = 2
private const val SHOWS_SCRGB = 4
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
private const val WORD_COLOR_SPACE = 10
private const val WORDS = 11
private const val MAX_MODIFIERS = 16
private const val VK_FORMAT_B8G8R8A8_UNORM = 44
private const val VK_FORMAT_B8G8R8A8_SRGB = 50
private const val VK_FORMAT_R16G16B16A16_SFLOAT = 97
private const val VK_COLOR_SPACE_HDR10_ST2084_EXT = 1000104008
private const val SURFACE_WAIT_MS = 1000
private const val PICTURE_IN_USE_SECONDS = 0.05
private const val FEWEST_IMAGES = 3
private const val MOST_IMAGES = 8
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

internal fun imagesFor(refreshMilliHertz: Int): Int {
    val shownDuringUse = ceil(PICTURE_IN_USE_SECONDS * refreshMilliHertz / 1000).toInt()
    return (shownDuringUse + 1).coerceIn(FEWEST_IMAGES, MOST_IMAGES)
}

internal fun shownFormats(
    tenBits: Boolean,
    scrgb: Boolean,
    hdr: Boolean,
): Int {
    val offered =
        listOf(
            SHOWS_TEN_BITS to (tenBits && hdr),
            SHOWS_HDR10 to (tenBits && hdr),
            SHOWS_SCRGB to (scrgb && hdr),
        )
    return offered.filter { (_, shown) -> shown }.sumOf { (flag, _) -> flag }
}

internal fun isBgra(vkFormat: Int): Boolean = vkFormat == VK_FORMAT_B8G8R8A8_UNORM || vkFormat == VK_FORMAT_B8G8R8A8_SRGB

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
    internal var presentation: MeasuredPresentation? = null

    var dropped = false
        private set

    fun drop() {
        dropped = true
        tellShown()
    }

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

    val newest get() = queue.lastOrNull() ?: shown

    fun isQueued(frame: WsiFrame) = queue.any { it === frame }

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

    fun takeNewest(): WsiFrame? {
        while (queue.size > 1) drop(queue.removeFirst())
        val newest = queue.removeFirstOrNull() ?: return shown.also { shown = null }
        shown?.let(::retire)
        shown = null
        return newest
    }

    fun close() {
        externalAttachments = 0
        dropAll()
        shown?.let(::retire)
        shown = null
    }

    private fun drop(frame: WsiFrame) {
        frame.drop()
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
    if (server.toplevelOf(surface)?.showing == true) return false
    val content = surface.wsi ?: return false
    content.advance()?.tellShown()
    return content.waiting
}

internal class HiddenFrames<W>(
    private val later: (() -> Unit) -> Unit,
    private val advance: (W) -> Boolean,
) {
    private val scheduled = HashSet<W>()

    fun schedule(window: W) {
        if (!synchronized(scheduled) { scheduled.add(window) }) return
        later {
            synchronized(scheduled) { scheduled.remove(window) }
            if (advance(window)) schedule(window)
        }
    }
}

internal class X11Frames(
    private val surfaceNow: () -> Surface?,
    private val moved: (from: Surface?, to: Surface?) -> Unit,
) {
    private val hidden = WsiContent()

    var surface: Surface? = null
        private set

    val waiting get() = hidden.waiting

    fun present(frame: WsiFrame): Surface? {
        val at = follow()
        if (at == null) hidden.add(frame) else at.presented(frame)
        return at
    }

    fun follow(): Surface? {
        val at = surfaceNow()?.takeUnless { it.destroyed }
        if (at !== surface) {
            surface?.detachExternalWsi()
            at?.attachExternalWsi()
            moved(surface, at)
            surface = at
        }
        if (at != null) {
            hidden.takeNewest()?.let {
                at.presented(it)
                it.swapchain.unref()
            }
        }
        return at
    }

    fun advance() = hidden.advance()?.tellShown()

    fun close() {
        surface?.detachExternalWsi()
        moved(surface, null)
        surface = null
        hidden.close()
    }
}

class WsiServer(
    private val server: WaylandServer,
    private val socketPath: String,
    private val bgraFrames: () -> Boolean,
    private val hdrFrames: () -> Boolean,
) {
    private val hidden by lazy { Handler(HandlerThread("wsi-hidden").apply { start() }.looper) }
    private val presenting = HashMap<Surface, Int>()
    private val x11Frames = HashMap<X11Frames, Int>()
    private val hiddenSurfaces = HiddenFrames<Surface>(::whenHiddenFrameIsDue) { synchronized(server) { advanceHidden(server, it) } }
    private val hiddenX11 = HiddenFrames<X11Frames>(::whenHiddenFrameIsDue, ::advanceUnlessShown)

    fun start() {
        server.x11SurfaceAppeared = ::x11SurfaceAppeared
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
        val words = IntArray(WORDS)
        val modifiers = LongArray(MAX_MODIFIERS)
        if (!Native.wsiReceive(fd, words, modifiers)) return Native.close(fd)
        val op = words[WORD_OP]
        if (op == QUERY) {
            Native.wsiAnswer(fd, shownFormats(Native.tenBitBuffers(), Native.scrgbBuffers(), hdrFrames()))
            return Native.close(fd)
        }
        if (op != CREATE && op != CREATE_V2) return Native.close(fd)
        val v2 = op == CREATE_V2
        if (v2 && isBgra(words[WORD_F]) && !bgraFrames()) return Native.close(fd)
        val x11 = wsiIsX11(op, words[WORD_E])
        val mailbox = wsiIsMailbox(op, words[WORD_E])
        val id = words[WORD_A]
        val topLevel = if (x11) findX11(id) ?: return Native.close(fd) else 0
        val surface = if (x11) null else find(Native.peerPid(fd), id) ?: return Native.close(fd)
        val width = words[WORD_B]
        val height = words[WORD_C]
        val images = minOf(words[WORD_D], imagesFor(server.output.refreshMilliHertz))
        val hdr10 = v2 && words[WORD_COLOR_SPACE] == VK_COLOR_SPACE_HDR10_ST2084_EXT
        val ptr = Native.wsiCreate(fd, width, height, images, v2, words[WORD_F], hdr10, modifiers, words[WORD_MODIFIERS])
        if (ptr == 0L) return Native.close(fd)
        Log.i(TAG, "${width}x$height for ${if (x11) "x11 0x${Integer.toHexString(id)}" else "process ${Native.peerPid(fd)}"}, ${if (mailbox) "newest frame" else "every frame"}, $images images${if (hdr10) ", hdr" else if (words[WORD_F] == VK_FORMAT_R16G16B16A16_SFLOAT) ", scrgb" else ""}")
        val swapchain = WsiSwapchain(ptr, width, height, mailbox = mailbox)
        val frames = if (surface == null) X11Frames({ server.xwayland?.surfaceOf(topLevel) }, ::moved) else null
        synchronized(server) {
            if (frames == null) {
                moved(null, surface)
            } else {
                x11Frames[frames] = topLevel
                frames.follow()
            }
        }
        try {
            while (Native.wsiReceive(fd, words, modifiers)) {
                if (words[WORD_OP] == HDR_METADATA) Native.wsiHdrMetadata(ptr, words, WORD_A)
                if (words[WORD_OP] != PRESENT) continue
                val frame = WsiFrame(swapchain, words[WORD_A], words[WORD_FENCE], awaitedId(words))
                if (frames != null) presentX11(frames, frame) else if (surface != null) present(surface, frame)
            }
        } finally {
            synchronized(server) {
                if (frames == null) {
                    moved(surface, null)
                } else {
                    x11Frames.remove(frames)
                    frames.close()
                }
            }
            swapchain.unref()
        }
    }

    private fun moved(
        from: Surface?,
        to: Surface?,
    ) {
        if (from != null) presenting.computeIfPresent(from) { _, swapchains -> (swapchains - 1).takeIf { it > 0 } }
        if (to != null) presenting.merge(to, 1, Int::plus)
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

    private fun findX11(windowId: Int): Int? {
        repeat(SURFACE_WAIT_MS / 10) {
            server.xwayland?.topLevelOf(windowId)?.let { return it }
            Thread.sleep(10)
        }
        Log.w(TAG, "no window around x11 window 0x${Integer.toHexString(windowId)}")
        return null
    }

    private fun present(
        surface: Surface,
        frame: WsiFrame,
    ) {
        synchronized(server) {
            if (surface.destroyed) return Native.wsiRelease(frame.swapchain.ptr, frame.index, frame.takeFence())
            surface.presented(frame)
        }
        presented(surface)
    }

    private fun presentX11(
        frames: X11Frames,
        frame: WsiFrame,
    ) {
        val surface = synchronized(server) { frames.present(frame) }
        if (surface != null) presented(surface) else hiddenX11.schedule(frames)
    }

    private fun presented(surface: Surface) {
        val renderer = synchronized(server) { server.toplevelOf(surface)?.also { it.drew() }?.renderer }
        if (renderer?.showing == true) renderer.requestFrame() else hiddenSurfaces.schedule(surface)
    }

    private fun x11SurfaceAppeared(windowId: Int) {
        hidden.post {
            synchronized(server) { x11Frames.filterValues { it == windowId }.keys.mapNotNull { it.follow() } }.forEach(::presented)
        }
    }

    private fun advanceUnlessShown(frames: X11Frames): Boolean =
        synchronized(server) {
            if (frames.surface == null) frames.advance()
            frames.waiting
        }

    private fun whenHiddenFrameIsDue(action: () -> Unit) {
        hidden.postDelayed(action, HIDDEN_FRAME_MS)
    }

    fun stoppedShowing(window: XdgToplevel) =
        synchronized(server) { presenting.keys.filter { server.toplevelOf(it) === window } }.forEach(hiddenSurfaces::schedule)
}
