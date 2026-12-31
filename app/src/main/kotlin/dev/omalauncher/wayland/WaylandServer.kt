package dev.omalauncher.wayland

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.compose.runtime.mutableStateListOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val TAG = "wl.server"

internal const val MAX_NESTING = 32

internal const val MAX_CLIENTS = 256

data class OutputInfo(
    val widthPx: Int,
    val heightPx: Int,
    val scale: Int,
    val physicalWidthMm: Int,
    val physicalHeightMm: Int,
    val refreshMilliHertz: Int = 60_000,
)

interface WindowManagerHooks {
    fun toplevelCreated(toplevel: XdgToplevel)

    fun toplevelMapped(toplevel: XdgToplevel)

    fun toplevelDestroyed(toplevel: XdgToplevel)

    fun toplevelDrew(toplevel: XdgToplevel)

    fun clientUnitsChanged(client: Client)

    fun toplevelLimitsChanged(toplevel: XdgToplevel)
}

class WaylandServer(
    private val socketPath: String,
    val windowManager: WindowManagerHooks,
    bgraFrames: () -> Boolean = { true },
    internal val hdrPeakNits: () -> Int? = { null },
) {
    val globals =
        listOf(
            Global("wl_compositor", 4, ::CompositorResource),
            Global("wl_subcompositor", 1, ::SubcompositorResource),
            Global("wl_shm", 1, ::ShmResource),
            Global("wl_output", 4, ::OutputResource),
            Global("wl_seat", 5, ::SeatResource),
            Global("wl_data_device_manager", 3, ::DataDeviceManager),
            Global("xdg_wm_base", 6, ::XdgWmBase),
            Global("zxdg_decoration_manager_v1", 1, ::DecorationManager),
            Global("wp_viewporter", 1, ::ViewporterResource),
            Global("wp_fractional_scale_manager_v1", 1, ::FractionalScaleManagerResource) { takesEveryEvent(it) && !sizesItselfInPixels(it) },
            Global("wp_single_pixel_buffer_manager_v1", 1, ::SinglePixelBufferManagerResource),
            Global("wp_alpha_modifier_v1", 1, ::AlphaModifierResource),
            Global("wp_content_type_manager_v1", 1, ::ContentTypeManagerResource),
            Global("wp_cursor_shape_manager_v1", 2, ::CursorShapeManagerResource),
            Global("zwp_idle_inhibit_manager_v1", 1, ::IdleInhibitManagerResource),
            Global("xwayland_shell_v1", 1, ::XwaylandShellResource),
            Global("zwp_text_input_manager_v3", 1, ::TextInputManager),
            Global("org_kde_kwin_server_decoration_manager", 1, ::ServerDecorationManager),
            Global("zwp_relative_pointer_manager_v1", 1, ::RelativePointerManagerResource) { offersPointerCapture() },
            Global("zwp_pointer_constraints_v1", 1, ::PointerConstraintsResource) { offersPointerCapture() },
            Global("zwp_tablet_manager_v2", 1, ::TabletManagerResource) { takesEveryEvent(it) },
            Global("wp_fifo_manager_v1", 1, ::FifoManagerResource),
            Global("wp_commit_timing_manager_v1", 1, ::CommitTimingManagerResource),
            Global("wp_presentation", 2, ::PresentationResource) { takesEveryEvent(it) },
            Global("wp_color_manager_v1", 1, ::ColorManagerResource) { hdrPeakNits() != null && takesEveryEvent(it) },
        )

    @Volatile
    var offersPointerCapture: () -> Boolean = { true }

    @Volatile
    var takesEveryEvent: (Client) -> Boolean = { true }

    @Volatile
    var sizesItselfInPixels: (Client) -> Boolean = { false }

    @Volatile
    var clientConnected: (Client) -> Unit = {}

    @Volatile
    var clientLeft: (Client) -> Unit = {}

    private var imageIdentities = 0

    internal fun nextImageIdentity(first: Int) = first + imageIdentities++

    val constraints = mutableStateListOf<PointerConstraint>()

    fun wantsPointerCapture(window: XdgToplevel) = constraints.toList().any { !it.spent && toplevelOf(it.surface) === window }

    val clients = mutableListOf<Client>()

    val idleInhibitors = mutableStateListOf<Surface>()

    @Volatile
    var xwayland: XwaylandHooks? = null
    var x11SurfaceAppeared: (windowId: Int) -> Unit = {}

    val popups = mutableListOf<XdgPopup>()
    val input = Input(this)
    val selection = Selection(this)

    @Volatile
    var output = OutputInfo(1080, 1920, 2, 70, 150)
        private set

    private val inputThread = Executors.newSingleThreadExecutor { task ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
                task.run()
            }, "wl-input")
        }

    fun postInput(block: Input.() -> Unit) = inputThread.execute { synchronized(this) { input.block() } }

    fun clipboardChanged() = inputThread.execute { synchronized(this) { selection.systemChanged() } }

    fun insertText(text: String) = inputThread.execute { synchronized(this) { selection.insert(text) } }

    internal val presentationTimes = PresentationTimes(this)
    internal val commitPacer = CommitPacer(this)

    private val serial = AtomicInteger(1)
    private var listenFd = -1

    fun nextSerial() = serial.getAndIncrement()

    private val wsi = WsiServer(this, "${socketPath.substringBeforeLast('/')}/omalauncher-wsi", bgraFrames) { hdrPeakNits() != null }

    fun start() {
        listenFd = Native.listen(socketPath)
        check(listenFd >= 0) { "cannot listen on $socketPath: errno ${-listenFd}" }
        Log.i(TAG, "listening on $socketPath")
        wsi.start()
        thread(name = "wl-accept", isDaemon = true) {
            while (true) {
                val fd = Native.accept(listenFd)
                if (fd < 0) {
                    Log.w(TAG, "accept failed: errno ${-fd}")
                    SystemClock.sleep(100)
                    continue
                }
                if (synchronized(this) { clients.size } >= MAX_CLIENTS) {
                    Log.w(TAG, "refusing a client: $MAX_CLIENTS already connected")
                    Native.close(fd)
                    continue
                }
                val client = Client(this, fd)
                synchronized(this) { clients += client }
                thread(name = "wl-client-$fd", isDaemon = true) {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                    clientConnected(client)
                    client.run()
                    clientLeft(client)
                }
            }
        }
    }

    fun outputsOf(client: Client) = client.all(OutputResource::class.java)

    @Synchronized
    fun updateOutput(info: OutputInfo) {
        if (info == output) return
        output = info
        clients.forEach { c -> outputsOf(c).forEach { it.sendState() } }
    }

    fun idlePrevented(window: XdgToplevel) = idleInhibitors.toList().any { toplevelOf(it) === window }

    fun toplevelOf(surface: Surface): XdgToplevel? {
        var s: Surface? = surface
        var hops = 0
        while (s != null && hops++ < MAX_NESTING) {
            when (val role = s.role) {
                is XdgSurface -> {
                    role.toplevel?.let { return it }
                    s = role.popup?.parent?.surface
                }
                is Subsurface -> s = role.parent
                else -> return null
            }
        }
        return null
    }

    fun rendererLeft(window: XdgToplevel) {
        wsi.stoppedShowing(window)
        answerWhileClosing(window)
    }

    fun stoppedShowing(window: XdgToplevel) {
        discardFeedback(window)
        wsi.stoppedShowing(window)
    }

    @Synchronized
    internal fun preferScale(
        window: XdgToplevel,
        scale: Int,
    ) {
        window.preferredScale = scale
        window.client
            .all(FractionalScaleResource::class.java)
            .filter { toplevelOf(it.surface) === window }
            .forEach { it.prefer(scale) }
    }

    @Synchronized
    fun discardFeedback(window: XdgToplevel) = window.client.all(Surface::class.java).filter { it.awaitsFeedback && toplevelOf(it) === window }.forEach { it.discardFeedback() }

    fun answerWhileClosing(window: XdgToplevel) {
        if (window.closing) main.postDelayed({ flushClosing(window, SystemClock.uptimeMillis().toInt()) }, HIDDEN_FRAME_MS)
    }

    @Synchronized
    internal fun flushClosing(
        window: XdgToplevel,
        timeMs: Int,
    ) {
        if (!window.closing || window.renderer != null) return
        window.client.all(Surface::class.java).filter { toplevelOf(it) === window }.forEach { it.flushFrames(timeMs) }
    }

    fun surfaceCommitted(surface: Surface) {
        val window = toplevelOf(surface)
        val renderer = window?.renderer
        if (renderer == null) surface.discardFeedback()
        when {
            renderer != null -> renderer.requestFrame()
            // A client may wait on the frame callbacks of a surface no window draws, a cursor say.
            surface.wantsFrame && window == null -> orphans.schedule(surface)
            surface.wantsFrame && window != null -> answerWhileClosing(window)
        }
    }

    fun contentChanged(surface: Surface) {
        synchronized(this) {
            (surface.role as? CursorRole)?.contentChanged()
            toplevelOf(surface)?.renderer
        }?.requestFrame()
    }

    @Synchronized
    fun surfaceDestroyed(surface: Surface) {
        input.surfaceDestroyed(surface)
        orphans.remove(surface)
    }

    private val main = Handler(Looper.getMainLooper())
    private val orphans = OrphanFrames()

    private inner class OrphanFrames {
        private val choreographer by lazy { Choreographer.getInstance() }
        private val waiting = LinkedHashSet<Surface>()
        private var scheduled = false

        fun schedule(surface: Surface) {
            waiting += surface
            if (scheduled) return
            scheduled = true
            main.post { choreographer.postFrameCallback(::flush) }
        }

        fun remove(surface: Surface) {
            waiting -= surface
        }

        private fun flush(nanos: Long) {
            synchronized(this@WaylandServer) {
                scheduled = false
                for (s in waiting) s.flushFrames((nanos / 1_000_000).toInt())
                waiting.clear()
            }
        }
    }
}
