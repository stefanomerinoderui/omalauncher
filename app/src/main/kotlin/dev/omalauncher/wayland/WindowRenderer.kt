package dev.omalauncher.wayland

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PerformanceHintManager
import android.os.Process
import android.view.Choreographer
import android.view.Display
import androidx.annotation.AnyThread
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class Layer(
    val surface: Surface,
    val store: PixelStore?,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val scale: Float,
    val inPopup: Boolean,
    val scaleY: Float = scale,
    val source: SourceRect? = null,
    val alpha: Int = OPAQUE_ALPHA,
)

data class SurfaceHit(
    val surface: Surface,
    val x: Float,
    val y: Float,
    val inPopup: Boolean = false,
    val scale: Float = 1f,
)

internal fun fitAspect(
    boxW: Int,
    boxH: Int,
    contentW: Float,
    contentH: Float,
): IntArray {
    if (boxW <= 0 || boxH <= 0 || contentW <= 0f || contentH <= 0f) return intArrayOf(0, 0, boxW, boxH)
    val singlePixel = contentW <= 1f && contentH <= 1f
    if (singlePixel) return intArrayOf(0, 0, boxW, boxH)
    val boxAspect = boxW.toFloat() / boxH
    val contentAspect = contentW / contentH
    if (kotlin.math.abs(boxAspect - contentAspect) / boxAspect < ASPECT_TOLERANCE) return intArrayOf(0, 0, boxW, boxH)
    val wider = contentAspect > boxAspect
    val w = if (wider) boxW else (boxH * contentAspect).roundToInt()
    val h = if (wider) (boxW / contentAspect).roundToInt() else boxH
    return intArrayOf((boxW - w) / 2, (boxH - h) / 2, w, h)
}

private const val ASPECT_TOLERANCE = 0.02f

internal class HardwareScale(
    val bufferWidth: Int,
    val bufferHeight: Int,
    val x: Int,
    val y: Int,
)

internal fun hardwareScale(
    layer: IntArray,
    storeWidth: Int,
    storeHeight: Int,
    viewWidth: Int,
    viewHeight: Int,
): HardwareScale? {
    val (x, y, w, h) = layer
    val singlePixel = storeWidth == 1 && storeHeight == 1
    if (singlePixel || storeWidth <= 0 || storeHeight <= 0 || w <= 0 || h <= 0) return null
    val scaleX = w.toFloat() / storeWidth
    val scaleY = h.toFloat() / storeHeight
    if (scaleX <= 1f || kotlin.math.abs(scaleX - scaleY) > scaleX * ASPECT_TOLERANCE) return null
    if (x < 0 || y < 0 || x + w > viewWidth + viewWidth / 200 || y + h > viewHeight + viewHeight / 200) return null
    val originX = (x / scaleX).roundToInt()
    val originY = (y / scaleX).roundToInt()
    val bufferWidth = maxOf((viewWidth / scaleX).roundToInt(), originX + storeWidth)
    val bufferHeight = maxOf((viewHeight / scaleX).roundToInt(), originY + storeHeight)
    if (bufferWidth > viewWidth || bufferHeight > viewHeight) return null
    return HardwareScale(bufferWidth, bufferHeight, originX, originY)
}

private fun fixed16(value: Float) = (value * 65536f).roundToInt()

/** Some Linux apps can't get as small as a phone screen: a minimum size wider than a phone, a big dialog. */
internal fun fitScale(
    w: Int,
    h: Int,
    viewW: Int,
    viewH: Int,
): Float = if (w <= 0 || h <= 0 || viewW <= 0 || viewH <= 0) 1f else minOf(1f, viewW.toFloat() / w, viewH.toFloat() / h)

internal fun centeredOffset(
    contentW: Float,
    contentH: Float,
    viewW: Int,
    viewH: Int,
): Pair<Float, Float> = (viewW - contentW).coerceAtLeast(0f) / 2f to (viewH - contentH).coerceAtLeast(0f) / 2f

private fun whole(
    rect: IntArray,
    out: IntArray,
): Int {
    rect.copyInto(out, 0, 0, 4)
    return 1
}

internal fun overlayBounds(
    layers: List<Layer>,
    width: Int,
    height: Int,
    out: IntArray,
): Boolean {
    var l = Int.MAX_VALUE
    var t = Int.MAX_VALUE
    var r = Int.MIN_VALUE
    var b = Int.MIN_VALUE
    for (layer in layers) {
        if (layer.store == null || layer.width <= 0 || layer.height <= 0) continue
        l = minOf(l, layer.x)
        t = minOf(t, layer.y)
        r = maxOf(r, layer.x + layer.width)
        b = maxOf(b, layer.y + layer.height)
    }
    out[0] = l.coerceAtLeast(0)
    out[1] = t.coerceAtLeast(0)
    out[2] = r.coerceAtMost(width)
    out[3] = b.coerceAtMost(height)
    return out[0] < out[2] && out[1] < out[3]
}

internal fun uncovered(
    rect: IntArray,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    out: IntArray,
): Int {
    val (l, t, r, b) = rect
    val cl = maxOf(left, l)
    val ct = maxOf(top, t)
    val cr = minOf(right, r)
    val cb = minOf(bottom, b)
    if (cl >= cr || ct >= cb) return whole(rect, out)
    var n = put(out, 0, l, t, r, ct)
    n = put(out, n, l, ct, cl, cb)
    n = put(out, n, cr, ct, r, cb)
    return put(out, n, l, cb, r, b)
}

private fun put(
    out: IntArray,
    n: Int,
    x0: Int,
    y0: Int,
    x1: Int,
    y1: Int,
): Int {
    if (x0 >= x1 || y0 >= y1) return n
    out[n * 4] = x0
    out[n * 4 + 1] = y0
    out[n * 4 + 2] = x1
    out[n * 4 + 3] = y1
    return n + 1
}

class WindowRenderer(
    private val server: WaylandServer,
    private val window: XdgToplevel,
    private val translucent: Boolean = false,
    private val display: () -> Display? = { null },
) {
    private val pacer = FramePacer(LINUX_APP_FPS)

    @Volatile
    var uncappedRefresh = false

    @Volatile
    var performanceHints: PerformanceHintManager? = null

    private var hintSession: PerformanceHintManager.Session? = null

    @Volatile
    private var lastDrawNanos = Long.MIN_VALUE / 2
    private var vsyncPeriod = 1_000_000_000L / 60
    private var periodRead = Long.MIN_VALUE / 2

    private val thread = HandlerThread("wl-render", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private var choreographer: Choreographer? = null
    private val frameRequested = AtomicBoolean(false)

    private val lock = ReentrantLock()

    @Volatile
    private var native = 0L
    val showing get() = native != 0L

    private var target: android.view.Surface? = null
    private var videoRate = 0

    private var width = 0
    private var height = 0
    private var bufferWidth = 0
    private var bufferHeight = 0

    @Volatile
    var background = 0xFF1A1B26.toInt()
        set(value) {
            if (value == field) return
            field = value
            redrawAll = true
            requestFrame()
        }

    @Volatile
    var visibleHeight = 0

    private var drawn: List<Layer> = emptyList()

    private var onPlane: Pair<WsiFrame, Layer>? = null
    private var copied: List<WsiFrame> = emptyList()
    private var drawnOverlay: List<Layer> = emptyList()
    private var showingOverlay = false
    private var overlayRedrawAll = true
    private val overlayRect = IntArray(4)

    @Volatile
    private var redrawAll = true
    private val dirty = IntArray(4)
    private val fills = IntArray(16)

    private var buffers = BufferDamage()
    private val callback = Choreographer.FrameCallback(::frame)

    @Volatile
    var scene: List<Layer> = emptyList()
        private set

    fun attach(
        surface: android.view.Surface,
        w: Int,
        h: Int,
    ) {
        lock.withLock {
            if (native != 0L) Native.windowRelease(native)
            native = Native.windowCreate(surface, w, h, translucent)
            onPlane = null
            copied = emptyList()
            drawnOverlay = emptyList()
            showingOverlay = false
            overlayRedrawAll = true
            width = w
            height = h
            bufferWidth = w
            bufferHeight = h
            buffers = BufferDamage()
            redrawAll = true
            target = surface
            videoRate = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) askForRefreshRate(surface)
        }
        requestFrame()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun askForRefreshRate(surface: android.view.Surface) {
        if (videoRate > 0) {
            surface.setFrameRate(videoRate.toFloat(), android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        } else {
            val fastest = if (uncappedRefresh) display()?.fastestRefreshRate() else null
            surface.setFrameRate(fastest ?: 0f, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
    }

    private fun followVideoRate(layers: List<Layer>) {
        val rate = windowVideoRate(layers, width, height)
        if (rate == videoRate) return
        videoRate = rate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) target?.let(::askForRefreshRate)
    }

    /** SurfaceHolder requires that no frame uses the surface once this returns. */
    fun detach() {
        lock.withLock {
            if (native != 0L) Native.windowRelease(native)
            native = 0L
            target = null
        }
        server.discardFeedback(window)
    }

    fun release() {
        detach()
        performanceHints = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) handler.post { reportWork(0) }
        handler.post(::discardEstimates)
        thread.quitSafely()
    }

    @AnyThread
    fun requestFrame() {
        if (!frameRequested.compareAndSet(false, true)) return
        if (System.nanoTime() - lastDrawNanos >= pacer.interval) {
            handler.post { frame(System.nanoTime()) }
        } else {
            handler.post(::awaitVsync)
        }
    }

    private fun awaitVsync() {
        val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
        c.postFrameCallback(callback)
    }

    private fun frame(nanos: Long) {
        if (nanos - periodRead > 1_000_000_000L) {
            periodRead = nanos
            display()?.refreshRate?.takeIf { it >= 1f }?.let { vsyncPeriod = (1_000_000_000L / it).toLong() }
        }
        pacer.rate = if (uncappedRefresh) (1_000_000_000.0 / vsyncPeriod).roundToInt() else LINUX_APP_FPS
        if (!pacer.draws(nanos, vsyncPeriod)) {
            awaitVsync()
            return
        }
        frameRequested.set(false)
        lastDrawNanos = maxOf(nanos, lastDrawNanos)
        val started = System.nanoTime()
        lock.withLock {
            if (native == 0L) return server.discardFeedback(window)
            val layers =
                synchronized(server) {
                    val time = (lastDrawNanos / 1_000_000).toInt()
                    buildScene().also { built -> built.forEach { it.surface.flushFrames(time) } }
                }
            followVideoRate(layers)
            val images = synchronized(server) { layers.map { it.surface.wsi?.advance() } }
            val feedback = synchronized(server) { layers.map { it.surface.takeShownFeedback() } }
            val complete = layers.map { it.surface }.filter { it.copied }
            val planeIndex = if (translucent) -1 else images.indexOfLast { it != null }
            val top = if (planeIndex >= 0) images[planeIndex] else null
            val topLayer = if (planeIndex >= 0) layers[planeIndex] else null
            val baseLayers = if (planeIndex >= 0) layers.subList(0, planeIndex) else layers
            val below = if (planeIndex >= 0) images.subList(0, planeIndex) else images
            val overlayLayers = if (planeIndex >= 0) layers.subList(planeIndex + 1, layers.size) else emptyList()
            val painted = fitBuffers(baseLayers, hasPlane = planeIndex >= 0)
            val copies = below.filterNotNull()
            if (copies != copied) redrawAll = true
            copied = copies
            redrawAll = collectDirty(painted) && !draw(painted, below)
            val measured = showOnPlane(top, topLayer, feedback.getOrElse(planeIndex) { emptyList() })
            overlayRedrawAll = drawOverlay(overlayLayers)
            synchronized(server) {
                images.forEach { it?.tellShown() }
                complete.forEach { it.shownOnce() }
            }
            estimate(feedback.filterIndexed { i, _ -> !measured || i != planeIndex }.flatten())
            if (synchronized(server) { layers.any { it.surface.wsi?.waiting == true || it.surface.awaitsFeedback } }) requestFrame()
            drawn = painted
            scene = layers
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) reportWork(System.nanoTime() - started)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun reportWork(nanos: Long) {
        val manager = performanceHints
        if (manager == null) {
            hintSession?.close()
            hintSession = null
            return
        }
        val session = hintSession ?: manager.createHintSession(intArrayOf(Process.myTid()), vsyncPeriod) ?: return
        hintSession = session
        session.reportActualWorkDuration(nanos.coerceAtLeast(1))
    }

    private fun showOnPlane(
        image: WsiFrame?,
        layer: Layer?,
        feedback: List<Feedback>,
    ): Boolean {
        if (image == null || layer == null) {
            if (onPlane != null) Native.windowHidePlane(native)
            onPlane = null
            return false
        }
        val known = image.presentation
        known?.let { server.presentationTimes.add(it, feedback) }
        if (onPlane?.first === image && onPlane?.second == layer) return known != null
        val (token, measured) = if (known == null && layer.surface.asksForTimes) server.presentationTimes.measure(vsyncPeriod) else 0L to null
        image.inPlane =
            Native.windowPresent(
                native,
                image.swapchain.ptr,
                image.index,
                image.takeFence(),
                layer.x,
                layer.y,
                layer.width,
                layer.height,
                layer.alpha,
                queued = !image.swapchain.mailbox,
                token,
                layer.surface.hdrNits ?: NOT_HDR,
            )
        if (measured != null) {
            server.presentationTimes.add(measured, feedback)
            image.presentation = measured
            if (!image.inPlane) server.presentationTimes.notShown(token)
        }
        onPlane = image to layer
        return image.presentation != null
    }

    private class Estimate(
        val posted: Long,
        val feedback: List<Feedback>,
    )

    private val estimates = ArrayList<Estimate>()

    private fun estimate(feedback: List<Feedback>) {
        if (feedback.isEmpty()) return
        estimates += Estimate(System.nanoTime(), feedback)
        if (estimates.size > 1) return
        val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            c.postVsyncCallback { data -> data.frameTimelines.first().let { answerEstimates(it.deadlineNanos, it.expectedPresentationTimeNanos) } }
        } else {
            c.postFrameCallback { vsync -> answerEstimates(vsync, vsync + vsyncPeriod) }
        }
    }

    private fun answerEstimates(
        deadline: Long,
        present: Long,
    ) {
        for (e in estimates) {
            val at = presentationAfter(e.posted, deadline, present, vsyncPeriod)
            server.presentationTimes.showed(e.posted, at, vsyncPeriod)
            server.presentationTimes.answer(e.feedback, at, vsyncPeriod, measured = false)
        }
        estimates.clear()
    }

    private fun discardEstimates() {
        synchronized(server) { estimates.forEach { e -> e.feedback.forEach(Feedback::discarded) } }
        estimates.clear()
    }

    private fun drawOverlay(layers: List<Layer>): Boolean {
        var damaged = false
        for (layer in layers) {
            val store = layer.store ?: continue
            if (synchronized(store) { store.takeDamage() } != null) damaged = true
        }
        if (layers.isEmpty() || !overlayBounds(layers, width, height, overlayRect)) {
            if (showingOverlay) Native.windowHideOverlay(native)
            showingOverlay = false
            drawnOverlay = layers
            return false
        }
        if (!overlayRedrawAll && !damaged && layers == drawnOverlay && showingOverlay) return false
        if (!Native.windowOverlayBegin(native, width, height, overlayRect)) return true
        for (layer in layers) {
            val store = layer.store ?: continue
            synchronized(store) {
                if (store.ptr != 0L) blitOverlay(layer, store)
            }
        }
        Native.windowOverlayEnd(native)
        showingOverlay = true
        drawnOverlay = layers
        return false
    }

    private fun blitOverlay(
        layer: Layer,
        store: PixelStore,
    ) {
        val source = layer.source
        Native.windowOverlayBlit(
            native,
            store.ptr,
            layer.x,
            layer.y,
            layer.width,
            layer.height,
            store.opaque,
            layer.alpha,
            fixed16(source?.x ?: 0f),
            fixed16(source?.y ?: 0f),
            fixed16(source?.width ?: store.width.toFloat()),
            fixed16(source?.height ?: store.height.toFloat()),
        )
    }

    private fun fitBuffers(
        layers: List<Layer>,
        hasPlane: Boolean = false,
    ): List<Layer> {
        val only = layers.singleOrNull()?.takeIf { !hasPlane && !translucent && it.source == null && visibleBottom() == height }
        val store = only?.store
        val scaled = store?.let { hardwareScale(intArrayOf(only.x, only.y, only.width, only.height), it.width, it.height, width, height) }
        val w = scaled?.bufferWidth ?: width
        val h = scaled?.bufferHeight ?: height
        if ((w != bufferWidth || h != bufferHeight) && Native.windowResize(native, w, h)) {
            bufferWidth = w
            bufferHeight = h
            buffers = BufferDamage()
            redrawAll = true
        }
        if (scaled == null || only == null || store == null || bufferWidth != w || bufferHeight != h) return layers
        return listOf(only.copy(x = scaled.x, y = scaled.y, width = store.width, height = store.height))
    }

    private fun collectDirty(layers: List<Layer>): Boolean {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = Int.MIN_VALUE
        var b = Int.MIN_VALUE
        for (layer in layers) {
            val store = layer.store ?: continue
            val d = synchronized(store) { store.takeDamage() } ?: continue
            val source = layer.source
            val ox = source?.x ?: 0f
            val oy = source?.y ?: 0f
            val sx = layer.width / (source?.width ?: store.width.toFloat())
            val sy = layer.height / (source?.height ?: store.height.toFloat())
            l = minOf(l, layer.x + floor((d[0] - ox) * sx).toInt().coerceIn(0, layer.width))
            t = minOf(t, layer.y + floor((d[1] - oy) * sy).toInt().coerceIn(0, layer.height))
            r = maxOf(r, layer.x + ceil((d[2] - ox) * sx).toInt().coerceIn(0, layer.width))
            b = maxOf(b, layer.y + ceil((d[3] - oy) * sy).toInt().coerceIn(0, layer.height))
        }
        if (redrawAll || layers != drawn) {
            l = 0
            t = 0
            r = bufferWidth
            b = bufferHeight
        }
        dirty[0] = l.coerceAtLeast(0)
        dirty[1] = t.coerceAtLeast(0)
        dirty[2] = r.coerceAtMost(bufferWidth)
        dirty[3] = b.coerceAtMost(bufferHeight)
        return dirty[0] < dirty[2] && dirty[1] < dirty[3]
    }

    private fun draw(
        layers: List<Layer>,
        images: List<WsiFrame?>,
    ): Boolean {
        val buffer = Native.windowBegin(native)
        if (buffer == 0L) return false
        buffers.repaint(buffer, Native.windowCanary(native), dirty, bufferWidth, bufferHeight)
        var cleared = false
        for ((i, layer) in layers.withIndex()) {
            val image = images.getOrNull(i)
            if (image != null) {
                if (!cleared) {
                    Native.windowClear(native, dirty, fills, whole(dirty, fills), background)
                    cleared = true
                }
                image.inPlane = false
                Native.windowBlitBuffer(native, image.swapchain.ptr, image.index, image.takeFence(), layer.x, layer.y, layer.width, layer.height, layer.alpha)
                continue
            }
            val store = layer.store ?: continue
            synchronized(store) {
                val live = store.ptr != 0L
                if (!cleared) {
                    val covers = live && layer.alpha == OPAQUE_ALPHA && (store.opaque || Native.storeOpaque(store.ptr))
                    val n = if (covers) uncovered(dirty, layer.x, layer.y, layer.x + layer.width, layer.y + layer.height, fills) else whole(dirty, fills)
                    Native.windowClear(native, dirty, fills, n, background)
                    cleared = true
                }
                if (live) blit(layer, store)
            }
        }
        if (!cleared) Native.windowClear(native, dirty, fills, whole(dirty, fills), background)
        buffers.drawn(buffer, Native.windowCanary(native))
        Native.windowEnd(native)
        return true
    }

    private fun blit(
        layer: Layer,
        store: PixelStore,
    ) {
        val source = layer.source
        Native.windowBlit(
            native,
            store.ptr,
            layer.x,
            layer.y,
            layer.width,
            layer.height,
            store.opaque,
            layer.alpha,
            fixed16(source?.x ?: 0f),
            fixed16(source?.y ?: 0f),
            fixed16(source?.width ?: store.width.toFloat()),
            fixed16(source?.height ?: store.height.toFloat()),
        )
    }

    private var contentOffset = 0f to 0f

    private fun buildScene(): List<Layer> {
        val g = window.xdg.effectiveGeometry
        val output = if (window.client.pixelUnits) 1 else server.output.scale
        val scale = drawnScale(output * fitScale(g.width * output, g.height * output, width, visibleBottom()))
        val layers = ArrayList<Layer>()
        contentOffset = centeredOffset(g.width * scale, g.height * scale, width, visibleBottom())
        addTree(layers, window.surface, contentOffset.first - g.x * scale, contentOffset.second - g.y * scale, scale, inPopup = false)
        for (popup in server.popups) {
            if (server.toplevelOf(popup.surface) !== window) continue
            val origin = geometryOrigin(popup.xdg, scale) ?: continue
            val pg = popup.xdg.effectiveGeometry
            addTree(layers, popup.surface, origin.first - pg.x * scale, origin.second - pg.y * scale, scale, inPopup = true)
        }
        return layers
    }

    private fun drawnScale(fitting: Float): Float {
        if (!window.client.scalesFractionally) return fitting
        val fraction = fractionalScale(fitting)
        if (fraction != offeredScale) {
            offeredScale = fraction
            handler.removeCallbacks(offerScale)
            handler.postDelayed(offerScale, SCALE_SETTLES_MS)
        }
        return scaleOf(fraction)
    }

    private var offeredScale = 0
    private val offerScale = Runnable { server.preferScale(window, offeredScale) }

    private fun addTree(
        layers: MutableList<Layer>,
        surface: Surface,
        x: Float,
        y: Float,
        scale: Float,
        inPopup: Boolean,
    ) {
        for (sub in surface.stack.below) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
        val store = surface.store
        val destination = surface.destination
        val crop = if (store == null) surface.bufferSource else surface.bufferSource?.within(store.width, store.height)
        val w = (destination?.first?.toFloat() ?: surface.contentWidth) * scale
        val h = (destination?.second?.toFloat() ?: surface.contentHeight) * scale
        if (destination != null && !window.stretch) {
            val fit = fitAspect(w.roundToInt(), h.roundToInt(), surface.contentWidth, surface.contentHeight)
            layers +=
                Layer(surface, store, x.roundToInt() + fit[0], y.roundToInt() + fit[1], fit[2], fit[3], fit[2].toFloat() / destination.first, inPopup, fit[3].toFloat() / destination.second, crop, surface.alpha)
        } else {
            layers += Layer(surface, store, x.roundToInt(), y.roundToInt(), w.roundToInt(), h.roundToInt(), scale, inPopup, source = crop, alpha = surface.alpha)
        }
        for (sub in surface.stack.above) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
    }

    private fun geometryOrigin(
        xdg: XdgSurface,
        scale: Float,
        depth: Int = 0,
    ): Pair<Float, Float>? {
        if (xdg.toplevel === window) return contentOffset
        val popup = xdg.popup ?: return null
        if (depth >= MAX_NESTING) return null
        val parent = geometryOrigin(popup.parent ?: return null, scale, depth + 1) ?: return null
        val p = popup.position
        val x = (parent.first + p.x * scale).coerceIn(0f, (width - p.width * scale).coerceAtLeast(0f))
        val y = (parent.second + p.y * scale).coerceIn(0f, (visibleBottom() - p.height * scale).coerceAtLeast(0f))
        return x to y
    }

    private fun visibleBottom() = visibleHeight.takeIf { it in 1..height } ?: height

    fun hitTest(
        x: Float,
        y: Float,
    ): SurfaceHit? {
        val layers = scene
        for (l in layers.asReversed()) {
            if ((l.store == null && l.surface.wsi == null) || l.surface.destroyed || x < l.x || y < l.y || x >= l.x + l.width || y >= l.y + l.height) continue
            val lx = (x - l.x) / l.scale
            val ly = (y - l.y) / l.scaleY
            if (!l.surface.takesInput(lx, ly)) continue
            return SurfaceHit(l.surface, lx, ly, l.inPopup, l.scale)
        }
        val base = layers.firstOrNull { it.surface === window.surface } ?: return null
        return SurfaceHit(base.surface, (x - base.x) / base.scale, (y - base.y) / base.scaleY, scale = base.scale)
    }

    val hasPopups get() = scene.any { it.inPopup }

    private companion object {
        /** Linux apps draw in software under proot: following a 120 Hz screen took twice the CPU and battery. */
        const val LINUX_APP_FPS = 60
        const val SCALE_SETTLES_MS = 150L
        const val NOT_HDR = -1
    }
}
