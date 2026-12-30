package dev.omalauncher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.wayland.AXIS_SOURCE_FINGER
import dev.omalauncher.wayland.AXIS_SOURCE_WHEEL
import dev.omalauncher.wayland.Client
import dev.omalauncher.wayland.Input
import dev.omalauncher.wayland.Keys
import dev.omalauncher.wayland.Size
import dev.omalauncher.wayland.Surface
import dev.omalauncher.wayland.SurfaceHit
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.WindowManagerHooks
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.wayland.roomFor
import kotlin.math.abs

class WindowManager : WindowManagerHooks {
    lateinit var server: WaylandServer
    private val main = Handler(Looper.getMainLooper())

    var focused by mutableStateOf<XdgToplevel?>(null)
        private set

    val appWindows = mutableStateListOf<XdgToplevel>()

    private val hidden = HashSet<XdgToplevel>()

    private val sizes = HashMap<XdgToplevel, Pair<Int, Int>>()

    var openAppWindow: (handle: String, floating: Size?) -> Unit = { _, _ -> }

    var floats: (XdgToplevel) -> Boolean = { false }

    private val choosingSize = HashSet<XdgToplevel>()

    var claim: (XdgToplevel) -> Boolean = { false }

    var release: (XdgToplevel) -> Unit = {}

    var created: (XdgToplevel) -> Unit = {}

    var focusGained: (XdgToplevel) -> Unit = {}

    private val embedded = HashSet<XdgToplevel>()

    /**
     * Handles tie Recents cards to windows. Cards outlive this process, so handles
     * carry a per-process session prefix: a stale card must never resolve to a
     * different window that happens to reuse its number after a restart.
     */
    private val handles = HashMap<String, XdgToplevel>()
    private val session = System.currentTimeMillis().toString(36)
    private var nextHandle = 1

    @MainThread
    fun windowByHandle(handle: String?) = handle?.let(handles::get)

    @MainThread
    fun handleOf(window: XdgToplevel) = handles.entries.firstOrNull { it.value === window }?.key

    val scale get() = server.output.scale

    override fun toplevelCreated(toplevel: XdgToplevel) {
        main.post {
            created(toplevel)
            if (claim(toplevel)) {
                embedded += toplevel
                return@post
            }
            appWindows += toplevel
            val handle = "$session-${nextHandle++}"
            handles[handle] = toplevel
            val external = toplevel.external
            when {
                toplevel.fullscreen || !floats(toplevel) -> openAppWindow(handle, null)
                external != null -> openAppWindow(handle, external.ownSize)
                else -> letChooseSize(toplevel)
            }
        }
    }

    private fun letChooseSize(window: XdgToplevel) {
        choosingSize += window
        synchronized(server) { window.configureOwnSize() }
    }

    override fun toplevelMapped(toplevel: XdgToplevel) {
        main.post {
            if (!choosingSize.remove(toplevel)) return@post
            val handle = handleOf(toplevel) ?: return@post
            openAppWindow(handle, shownSize(toplevel))
        }
    }

    private fun shownSize(window: XdgToplevel): Size {
        val size = synchronized(server) { window.xdg.effectiveGeometry }
        val unit = if (window.client.pixelUnits) 1 else scale
        return Size(size.width * unit, size.height * unit)
    }

    @MainThread
    fun reopen(window: XdgToplevel): Boolean {
        val handle = handleOf(window) ?: return false
        openAppWindow(handle, if (window.fullscreen || !floats(window)) null else shownSize(window))
        return true
    }

    override fun toplevelDestroyed(toplevel: XdgToplevel) {
        main.post {
            if (embedded.remove(toplevel)) release(toplevel)
            appWindows -= toplevel
            handles.values.remove(toplevel)
            sizes -= toplevel
            hidden -= toplevel
            choosingSize -= toplevel
            suspendHidden()
            if (focused === toplevel) focus(null)
            if (focused?.client !== toplevel.client) synchronized(server) { toplevel.client.makeRoom(null) }
        }
    }

    override fun clientUnitsChanged(client: Client) {
        main.post {
            synchronized(server) {
                sizes.keys.filter { it.client === client }.forEach(::configureAgain)
            }
        }
    }

    override fun toplevelLimitsChanged(toplevel: XdgToplevel) {
        main.post { synchronized(server) { configureAgain(toplevel) } }
    }

    private fun configureAgain(window: XdgToplevel) {
        window.forgetConfigure()
        configure(window)
    }

    @MainThread
    fun applyAppLayout(
        window: XdgToplevel,
        width: Int,
        height: Int,
    ) {
        val size = width to height
        val resized = sizes.put(window, size).let { it != null && it != size }
        synchronized(server) { configure(window) }
        if (resized) repeatMissedSize(window, size)
    }

    private fun repeatMissedSize(
        window: XdgToplevel,
        size: Pair<Int, Int>,
    ) {
        for (delay in MISSED_SIZE_CHECKS_MS) {
            main.postDelayed({ if (sizes[window] == size) synchronized(server) { window.repeatMissedSize() } }, delay)
        }
    }

    @MainThread
    fun setHidden(
        window: XdgToplevel,
        value: Boolean,
    ) {
        if (value) hidden += window else hidden -= window
        suspendHidden()
    }

    private fun suspendHidden() {
        val suspended = hiddenPrograms(appWindows + embedded, hidden, XdgToplevel::program)
        synchronized(server) { for (window in appWindows) window.suspend(window.program in suspended) }
    }

    fun setFullscreen(
        window: XdgToplevel,
        on: Boolean,
    ) = synchronized(server) {
        window.requestFullscreen(on)
        configure(window)
    }

    fun close(window: XdgToplevel) = synchronized(server) { window.close() }

    @MainThread
    fun focus(toplevel: XdgToplevel?) {
        val previous = focused
        focused = toplevel
        synchronized(server) {
            server.input.setKeyboardFocus(toplevel?.surface)
            listOfNotNull(previous, toplevel).distinct().forEach { configure(it) }
        }
        toplevel?.let(focusGained)
    }

    /** Ctrl+= and Ctrl+- are foot's font-increase and font-decrease. */
    @MainThread
    fun zoom(
        window: XdgToplevel,
        steps: Int,
    ) {
        if (window !== focused || steps == 0) return
        val code = if (steps > 0) Keys.KEY_EQUAL else Keys.KEY_MINUS
        server.postInput {
            key(Keys.KEY_LEFTCTRL, true)
            repeat(abs(steps)) {
                key(code, true)
                key(code, false)
            }
            key(Keys.KEY_LEFTCTRL, false)
        }
    }

    private fun configure(window: XdgToplevel) {
        val (w, h) = sizes[window] ?: return
        val unit = if (window.client.pixelUnits) 1 else scale
        val room = roomFor(Size(w / unit, h / unit), window.external?.minimumSize?.takeUnless { window.fullscreen })
        if (window === focused && window.external != null) window.client.makeRoom(room)
        window.configure(room.width, room.height, window === focused)
    }

    private val taps =
        TapClicks(
            now = SystemClock::uptimeMillis,
            later = { millis, action -> main.postDelayed({ server.postInput { action() } }, millis) },
            button = { code, pressed -> server.input.pointerButton(code, pressed) },
        )

    override fun toplevelDrew(toplevel: XdgToplevel) = taps.drew(toplevel)

    private fun postPointer(block: Input.() -> Unit) =
        server.postInput {
            taps.finish()
            block()
        }

    fun pointerMove(hit: SurfaceHit?) = postPointer { pointerMotion(hit?.surface, hit?.x ?: 0f, hit?.y ?: 0f) }

    fun pointerButton(
        button: Int,
        pressed: Boolean,
    ) = postPointer { pointerButton(button, pressed) }

    fun fingerDown(
        window: XdgToplevel,
        hit: SurfaceHit,
    ) = postPointer {
        pointerMotion(hit.surface, hit.x, hit.y)
        taps.moved(window)
    }

    fun click(
        window: XdgToplevel,
        hit: SurfaceHit,
        button: Int,
    ) = server.postInput {
        if (hit.surface.client.pixelUnits) {
            taps.click(button, drawing = window.drewWithin(DRAWING_MS))
        } else {
            pointerButton(button, true)
            pointerButton(button, false)
        }
    }

    fun scroll(
        dx: Float,
        dy: Float,
    ) = postPointer { pointerAxis(dx, dy, AXIS_SOURCE_FINGER) }

    private val wheelX = WheelSteps()
    private val wheelY = WheelSteps()

    @MainThread
    fun wheel(
        x: Float,
        y: Float,
    ) {
        val stepsX = wheelX.add(x)
        val stepsY = wheelY.add(y)
        postPointer { pointerAxis(x * WHEEL_STEP, y * WHEEL_STEP, AXIS_SOURCE_WHEEL, stepsX, stepsY) }
    }

    fun wantsTouch(surface: Surface) = !surface.client.pixelUnits && synchronized(server) { server.input.wantsTouch(surface) }

    fun wantsTablet(surface: Surface) = synchronized(server) { server.input.tablet.wantsTablet(surface) }

    fun stylusSample(
        hit: SurfaceHit?,
        eraser: Boolean,
        down: Boolean,
        pressure: Float,
        distance: Float,
        tiltX: Float,
        tiltY: Float,
        buttons: Int,
        timeMs: Int,
    ) = server.postInput {
        tablet.sample(hit?.surface, eraser, down, hit?.x ?: 0f, hit?.y ?: 0f, pressure, distance, tiltX, tiltY, buttons, timeMs)
    }

    fun stylusLeave(timeMs: Int = SystemClock.uptimeMillis().toInt()) = server.postInput { tablet.leave(timeMs) }

    fun touchDown(
        hit: SurfaceHit,
        id: Int,
    ) = server.postInput { touchDown(hit.surface, id, hit.x, hit.y) }

    fun touchMotion(
        id: Int,
        x: Float,
        y: Float,
    ) = server.postInput { touchMotion(id, x, y) }

    fun touchUp(id: Int) = server.postInput { touchUp(id) }

    fun onTextCursorRow(hit: SurfaceHit) =
        synchronized(server) {
            val (_, y, _, height) = server.input.textCursor(hit.surface) ?: return@synchronized false
            hit.y >= y && hit.y < y + height
        }

    fun scrollStop() = server.postInput { pointerAxisStop() }

    private fun dismissPopups(window: XdgToplevel) =
        synchronized(server) {
            server.popups.filter { server.toplevelOf(it.surface) === window }.asReversed().forEach { it.dismiss() }
        }

    @MainThread
    fun onPress(
        window: XdgToplevel,
        hit: SurfaceHit?,
    ): Boolean {
        if (window.renderer?.hasPopups == true && hit?.inPopup != true) {
            dismissPopups(window)
            return false
        }
        if (window !== focused) focus(window)
        return hit != null
    }
}

internal fun <W> hiddenPrograms(
    windows: List<W>,
    hidden: Set<W>,
    programOf: (W) -> Any,
): Set<Any> = windows.groupBy(programOf).filterValues { hidden.containsAll(it) }.keys

private const val WHEEL_STEP = 10f
private const val DRAWING_MS = 500L
private val MISSED_SIZE_CHECKS_MS = longArrayOf(400, 1200, 3000)
