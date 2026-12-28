package dev.omalauncher

import android.annotation.SuppressLint
import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.omalauncher.ui.KeyboardButton
import dev.omalauncher.ui.ownKeyboardHeight
import androidx.core.graphics.createBitmap
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import dev.omalauncher.linux.AppOrientation
import dev.omalauncher.ui.ExtraKeys
import dev.omalauncher.ui.ImagePicker
import dev.omalauncher.ui.KeyboardSink
import dev.omalauncher.theme.Style
import dev.omalauncher.theme.LauncherStyle
import dev.omalauncher.ui.LeftToRight
import dev.omalauncher.ui.WidgetAsks
import dev.omalauncher.ui.Mono
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.Mark
import dev.omalauncher.ui.ScreenPad
import dev.omalauncher.ui.ConfinedCursor
import dev.omalauncher.ui.linuxCursor
import dev.omalauncher.ui.linuxWindowInput
import dev.omalauncher.ui.terminal.AsciiArt
import dev.omalauncher.ui.terminal.LaunchSplash
import dev.omalauncher.ui.terminal.NativeTerminalView
import dev.omalauncher.ui.terminal.TerminalColors
import dev.omalauncher.ui.terminal.TerminalWindows
import dev.omalauncher.wayland.BTN_EXTRA
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_MIDDLE
import dev.omalauncher.wayland.BTN_RIGHT
import dev.omalauncher.wayland.BTN_SIDE
import dev.omalauncher.wayland.STYLUS_BUTTON_PRIMARY
import dev.omalauncher.wayland.STYLUS_BUTTON_SECONDARY
import dev.omalauncher.wayland.WindowRenderer
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.wayland.stylusTiltDegrees
import kotlinx.coroutines.flow.first

class LinuxWindowActivity : LauncherActivity() {
    private var window: XdgToplevel? = null
    private val imagePicker = ImagePicker(this) { runtime }
    private val asks = WidgetAsks(this)

    private var terminal: TerminalWindows.Window? = null
    private var terminalView: NativeTerminalView? = null

    private var facesLoaded = false
    private val closeWhenEnded = { closeInstantly() }

    override fun create(savedInstanceState: Bundle?) {
        openOverPrevious { runtime.linuxWindowShown.tryEmit(Unit) }
        if (intent.data?.host == TerminalWindows.HOST) return createTerminal()
        val window = runtime.wm.windowByHandle(intent.data?.lastPathSegment)
        if (window == null) {
            finishAndRemoveTask()
            return
        }
        this.window = window
        setInstantContent {
            LeftToRight { AppWindow(runtime, window, game) }
            BackHandler { backInstantly() }
            LaunchedEffect(window) {
                snapshotFlow { window in runtime.wm.appWindows }.first { !it }
                closeInstantly()
            }
            LaunchedEffect(window) { snapshotFlow { window.appId }.collect { applyAppDisplay(window) } }
            LaunchedEffect(window) {
                snapshotFlow { runtime.appOf(window)?.let(runtime.linuxApps::displayOf) }.collect { applyAppDisplay(window) }
            }
            LaunchedEffect(window) { snapshotFlow { window.fullscreen }.collect(::showFullscreen) }
            LaunchedEffect(window) { snapshotFlow { game || runtime.programKeepsScreenOn || runtime.server.idlePrevented(window) }.collect(::keepScreenOn) }
            val label = runtime.displayName(window.appId, window.title)
            val appIcon = runtime.windowIcon(window, label)
            LaunchedEffect(label, appIcon, Palette.accent) { describeTask(label, appIcon?.asAndroidBitmap()) }
        }
    }

    private var game by mutableStateOf(false)

    private fun applyGameMode(active: Boolean) {
        val on = active && game
        runtime.audio.gameMode = on
        if (on) runtime.trimMemoryForGame()
        getWindow().setSustainedPerformanceMode(on && getSystemService(PowerManager::class.java).isSustainedPerformanceModeSupported)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) reportGameState(on)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun reportGameState(playing: Boolean) {
        val state = GameState(false, if (playing) GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE else GameState.MODE_NONE)
        runCatching { getSystemService(GameManager::class.java)?.setGameState(state) }
            .onFailure { Log.w(TAG, "game state", it) }
    }

    private fun applyAppDisplay(window: XdgToplevel) {
        val app = runtime.appOf(window) ?: return
        val display = runtime.linuxApps.displayOf(app)
        runtime.pinOutput(window, display.orientation)
        runtime.pinOutput(app.id, null)
        requestedOrientation =
            when (display.orientation) {
                AppOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                AppOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                null -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        if (display.fullscreen) runtime.wm.setFullscreen(window, true)
        game = display.game
        window.stretch = display.stretch
        window.renderer?.requestFrame()
        applyGameMode(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showFullscreen(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) fillScreen(on)
        val frame = getWindow()
        frame.attributes =
            frame.attributes.apply {
                layoutInDisplayCutoutMode =
                    when {
                        !on -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }
        val controller = WindowCompat.getInsetsController(frame, frame.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private var filledFromFloating = false

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun fillScreen(on: Boolean) {
        if (on == filledFromFloating || (on && !isInMultiWindowMode)) return
        filledFromFloating = on
        val request = if (on) FULLSCREEN_MODE_REQUEST_ENTER else FULLSCREEN_MODE_REQUEST_EXIT
        requestFullscreenMode(request) { }
    }

    private fun createTerminal() {
        val terminal = runtime.terminalWindows[intent.data?.lastPathSegment]
        if (terminal == null) {
            finishAndRemoveTask()
            return
        }
        this.terminal = terminal
        terminal.onEnd = closeWhenEnded
        val font = runtime.terminalFont
        setInstantContent {
            LeftToRight { TerminalWindow(terminal) }
            BackHandler { backInstantly() }
            val theme = runtime.themes.current
            LaunchedEffect(theme) { terminalView?.colors = TerminalColors.from(theme?.colors.orEmpty()) }
            LaunchedEffect(font.size) {
                terminalView?.let {
                    it.emPx = font.emPx(terminal.ownSize ?: font.size)
                    it.padPx = font.padPx
                }
            }
            LaunchedEffect(font.family) {
                val faces = runtime.terminalWindows.faces(font.family)
                terminalView?.let {
                    it.faces = faces
                    facesLoaded = true
                    startTerminal(it)
                }
            }
            val appIcon = runtime.iconNamed(terminal.agent?.name ?: terminal.name)
            LaunchedEffect(appIcon, Palette.accent) { describeTask(terminal.name, appIcon?.asAndroidBitmap()) }
        }
    }

    @Composable
    private fun TerminalWindow(terminal: TerminalWindows.Window) {
        var sink by remember { mutableStateOf<KeyboardSink?>(null) }
        val splash =
            remember {
                if (terminal.session != null) return@remember null
                val picked = LauncherStyle.style[Style.TERMINAL_SPLASH]
                AsciiArt.ALL.filter { it.name in picked }.randomOrNull()
            }
        var ready by remember { mutableStateOf(false) }
        var typed by remember { mutableStateOf(false) }
        val density = LocalDensity.current
        val keyboard = ownKeyboardHeight(sink)
        Box(Modifier.fillMaxSize().background(Palette.background).systemBarsPadding()) {
            AndroidView(factory = { KeyboardSink(it, runtime.keyboard).also { v -> sink = v } }, modifier = Modifier.size(1.dp))
            Column(Modifier.fillMaxSize().padding(bottom = with(density) { keyboard.toDp() })) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        factory = { context ->
                            NativeTerminalView(context).also { v ->
                                terminalView = v
                                val font = runtime.terminalFont
                                v.emPx = font.emPx(terminal.ownSize ?: font.size)
                                v.padPx = font.padPx
                                v.colors = TerminalColors.from(runtime.themes.current?.colors.orEmpty())
                                v.onTap = { sink?.takeUnless { it.showing }?.show() }
                                v.onFirstContent = { ready = true }
                                v.onInput = { typed = true }
                                v.onGrid = { _, _, _, _ -> startTerminal(v) }
                                terminal.session?.let { v.session = it }
                                if (hasWindowFocus()) takeKeyboard()
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (splash != null) LaunchSplash(terminal.name, ready, typed, splash, Modifier.background(Palette.background))
                    if (LauncherStyle.style[Style.KEYBOARD_BUTTON]) KeyboardButton(Modifier.align(Alignment.BottomEnd)) { sink?.toggle() }
                }
                if (keyboard > 0) ExtraKeys(runtime, Modifier.background(Palette.background))
            }
        }
    }

    /** Claude Code doesn't draw its first frame again whole after a resize. */
    private fun startTerminal(v: NativeTerminalView) {
        val terminal = terminal ?: return
        if (terminal.session != null || !facesLoaded || v.columns == 0) return
        v.session =
            runCatching { runtime.terminalWindows.start(terminal, v.columns, v.rows, v.cellWidth, v.cellHeight) }.getOrElse {
                Log.w(TAG, "can't start the terminal", it)
                runtime.terminalWindows.close(terminal)
                closeInstantly()
                return
            }
    }

    private fun takeKeyboard() {
        val v = terminalView ?: return
        runtime.keyboard.target = v
        v.keyboardFocus = true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val v = terminalView ?: return
        if (hasFocus) {
            takeKeyboard()
        } else {
            if (runtime.keyboard.target === v) runtime.keyboard.target = null
            v.keyboardFocus = false
        }
    }

    override fun onStart() {
        super.onStart()
        runtime.screenStarted()
        window?.let { runtime.wm.setHidden(it, false) }
    }

    override fun onResume() {
        super.onResume()
        window?.let(runtime.wm::focus)
        applyGameMode(true)
        if (terminal != null) takeKeyboard()
        runtime.keyboard.imagePicker = imagePicker
        asks.resumed(runtime)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) window?.let(runtime.wm::focus) else releaseInput()
    }

    private fun releaseInput() {
        runtime.keyboard.releaseHeld()
        runtime.gamepad.release(SystemClock.uptimeMillis())
        runtime.wm.stylusLeave()
    }

    override fun onStop() {
        super.onStop()
        runtime.screenStopped()
        window?.takeIf { it in runtime.wm.appWindows }?.let { runtime.wm.setHidden(it, true) }
    }

    override fun onDestroy() {
        super.onDestroy()
        terminal?.let { t ->
            if (runtime.keyboard.target === terminalView) runtime.keyboard.target = null
            if (t.onEnd === closeWhenEnded) t.onEnd = null
            if (isFinishing) runtime.terminalWindows.close(t)
        }
        val w = window ?: return
        if (isFinishing) runtime.pinOutput(w, null)
        if (isFinishing && w in runtime.wm.appWindows) runtime.wm.close(w)
    }

    // Lint flags super.dispatchKeyEvent: ComponentActivity marks its override @RestrictTo, but Activity's is public API.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (runtime.gamepad.key(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.isMetaPressed && event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) backInstantly()
            return true
        }
        if (terminal != null) {
            if (event.keyCode == KeyEvent.KEYCODE_W && event.isMetaPressed && event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) closeInstantly()
                return true
            }
            if (runtime.keyboard.target === terminalView && runtime.keyboard.handle(event)) return true
            return super.dispatchKeyEvent(event)
        }
        if (runtime.keyboard.handle(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) runtime.gamepad.screenTouched()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = runtime.gamepad.motion(ev) || super.dispatchGenericMotionEvent(ev)

    /** Android sends the lift of keys held as the window goes, like Super, elsewhere. */
    override fun onPause() {
        super.onPause()
        applyGameMode(false)
        releaseInput()
        if (runtime.keyboard.imagePicker === imagePicker) runtime.keyboard.imagePicker = null
        asks.paused(runtime)
    }

    private companion object {
        const val TAG = "linux-window"
    }
}

@Composable
private fun AppWindow(
    runtime: Runtime,
    window: XdgToplevel,
    game: Boolean,
) {
    var sink by remember { mutableStateOf<KeyboardSink?>(null) }
    var surfaceView by remember { mutableStateOf<WindowSurfaceView?>(null) }
    val background = Palette.background.toArgb()
    val density = LocalDensity.current
    val keyboard = ownKeyboardHeight(sink)
    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.background)
            .then(if (window.fullscreen) Modifier else Modifier.systemBarsPadding()),
    ) {
        AndroidView(
            factory = { KeyboardSink(it, runtime.keyboard).also { v -> sink = v } },
            modifier = Modifier.size(1.dp),
        )
        // A SurfaceView that changes size shows its last frame stretched until the next one.
        AndroidView(
            factory = { context -> WindowSurfaceView(context, runtime, window).also { surfaceView = it } },
            update = {
                it.background = background
                it.capturesPointer = runtime.server.wantsPointerCapture(window)
                it.game = game
            },
            modifier = Modifier.fillMaxSize(),
        )
        val keyboardHeight = with(density) { keyboard.toDp() }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(keyboardHeight).background(Palette.background))
        Column(Modifier.fillMaxSize().padding(bottom = keyboardHeight)) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { surfaceView?.visibleHeight = it.height },
            ) {
                // Over the SurfaceView, which Compose's pointer input doesn't reach.
                Box(
                    Modifier
                        .fillMaxSize()
                        .linuxCursor(runtime.server, window)
                        .linuxWindowInput(runtime.wm, window) { sink?.takeUnless { it.showing }?.show() },
                ) {
                    ConfinedCursor(runtime.server, window)
                    AndroidView(
                        factory = { StylusOverlayView(it, runtime.wm, window) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                val pad = runtime.appOf(window)?.let(runtime.linuxApps::padOf) == true
                if (pad && keyboard == 0 && !runtime.gamepad.controllerUsed) ScreenPad(runtime.gamepad)
                WindowSettingsOverlay(runtime, window, fades = window.fullscreen && keyboard == 0) { sink?.toggle() }
            }
            // Only over a docked keyboard: a hardware keyboard's toolbar takes no height.
            if (keyboard > 0) ExtraKeys(runtime, Modifier.background(Palette.background))
        }
    }
}

private class WindowSurfaceView(
    context: Context,
    private val runtime: Runtime,
    private val window: XdgToplevel,
) : SurfaceView(context),
    SurfaceHolder.Callback {
    private val renderer = WindowRenderer(runtime.server, window, display = ::getDisplay)

    var background by renderer::background

    var game = false
        set(value) {
            field = value
            renderer.performanceHints =
                if (value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(PerformanceHintManager::class.java) else null
        }

    var capturesPointer = false
        set(value) {
            if (value == field) return
            field = value
            updatePointerCapture()
        }

    private var capturedButtons = 0

    private var surfaceWidth = 0
    private var surfaceHeight = 0

    var visibleHeight = 0
        set(value) {
            if (value == field) return
            field = value
            layoutWindow()
        }

    private fun layoutWindow() {
        if (surfaceWidth == 0) return
        val h = if (visibleHeight in 1..surfaceHeight) visibleHeight else surfaceHeight
        renderer.visibleHeight = h
        runtime.wm.applyAppLayout(window, surfaceWidth, h)
    }

    init {
        holder.addCallback(this)
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
    }

    private fun updatePointerCapture() {
        if (capturesPointer && hasWindowFocus()) {
            requestFocus()
            requestPointerCapture()
        } else {
            releasePointerCapture()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (capturesPointer) updatePointerCapture()
    }

    override fun onPointerCaptureChange(hasCapture: Boolean) {
        super.onPointerCaptureChange(hasCapture)
        capturedButtons = 0
        runtime.server.postInput { setPointerCapture(window, hasCapture) }
        if (!hasCapture && capturesPointer && hasWindowFocus()) requestPointerCapture()
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        val relative = event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            var dx = 0f
            var dy = 0f
            for (i in 0..event.historySize) {
                val past = i < event.historySize
                val axisX = if (relative) MotionEvent.AXIS_X else MotionEvent.AXIS_RELATIVE_X
                val axisY = if (relative) MotionEvent.AXIS_Y else MotionEvent.AXIS_RELATIVE_Y
                dx += if (past) event.getHistoricalAxisValue(axisX, i) else event.getAxisValue(axisX)
                dy += if (past) event.getHistoricalAxisValue(axisY, i) else event.getAxisValue(axisY)
            }
            val scale = renderer.scene.firstOrNull { it.surface === window.surface }?.scale ?: 1f
            if (dx != 0f || dy != 0f) runtime.server.postInput { capturedMotion(dx / scale, dy / scale) }
        }
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            runtime.wm.wheel(event.getAxisValue(MotionEvent.AXIS_HSCROLL), -event.getAxisValue(MotionEvent.AXIS_VSCROLL))
        }
        sendButtons(event.buttonState)
        return true
    }

    private fun sendButtons(buttons: Int) {
        for ((bit, code) in CAPTURED_BUTTONS) {
            if (buttons and bit != capturedButtons and bit) runtime.wm.pointerButton(code, buttons and bit != 0)
        }
        capturedButtons = buttons
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER or InputDevice.SOURCE_CLASS_JOYSTICK or InputDevice.SOURCE_CLASS_TRACKBALL)
        }
        window.renderer = renderer
    }

    override fun onDetachedFromWindow() {
        if (window.renderer === renderer) window.renderer = null
        renderer.release()
        super.onDetachedFromWindow()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        surfaceWidth = width
        surfaceHeight = height
        renderer.uncappedRefresh = runtime.gpu.active
        renderer.attach(holder.surface, width, height)
        layoutWindow()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = renderer.detach()
}

private class StylusOverlayView(
    context: Context,
    private val wm: dev.omalauncher.ui.WindowManager,
    private val window: XdgToplevel,
) : View(context) {
    private var touching = false
    private var hovering = false

    private fun isStylus(event: MotionEvent): Boolean {
        if (event.pointerCount <= 0) return false
        val tool = event.getToolType(0)
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun buttonsOf(state: Int): Int =
        (if (state and MotionEvent.BUTTON_STYLUS_PRIMARY != 0) STYLUS_BUTTON_PRIMARY else 0) or
            (if (state and MotionEvent.BUTTON_STYLUS_SECONDARY != 0) STYLUS_BUTTON_SECONDARY else 0)

    private fun emit(
        event: MotionEvent,
        down: Boolean,
        history: Int = -1,
    ) {
        val renderer = window.renderer ?: return
        val x = if (history >= 0) event.getHistoricalX(0, history) else event.x
        val y = if (history >= 0) event.getHistoricalY(0, history) else event.y
        val hit = renderer.hitTest(x, y)
        val pressure = if (history >= 0) event.getHistoricalPressure(0, history) else event.pressure
        val distance =
            if (history >= 0) event.getHistoricalAxisValue(MotionEvent.AXIS_DISTANCE, 0, history) else event.getAxisValue(MotionEvent.AXIS_DISTANCE)
        val tilt =
            if (history >= 0) event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, history) else event.getAxisValue(MotionEvent.AXIS_TILT)
        val orientation =
            if (history >= 0) {
                event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, 0, history)
            } else {
                event.getAxisValue(MotionEvent.AXIS_ORIENTATION)
            }
        val (tiltX, tiltY) = stylusTiltDegrees(tilt, orientation)
        val time = (if (history >= 0) event.getHistoricalEventTime(history) else event.eventTime).toInt()
        val eraser = event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER
        wm.stylusSample(hit, eraser, down, pressure, distance, tiltX, tiltY, buttonsOf(event.buttonState), time)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!isStylus(event)) return false
        val hit = window.renderer?.hitTest(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                if (hit == null || !wm.wantsTablet(hit.surface)) {
                    if (hovering) {
                        hovering = false
                        wm.stylusLeave(event.eventTime.toInt())
                    }
                    return false
                }
                hovering = true
                for (h in 0 until event.historySize) emit(event, down = false, history = h)
                emit(event, down = false)
                return true
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (!hovering) return false
                hovering = false
                wm.stylusLeave(event.eventTime.toInt())
                return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touching && !isStylus(event)) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = window.renderer?.hitTest(event.x, event.y)
                if (hit == null || !wm.wantsTablet(hit.surface)) return false
                if (!wm.onPress(window, hit)) return true
                touching = true
                hovering = false
                emit(event, down = true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touching) return false
                for (h in 0 until event.historySize) emit(event, down = true, history = h)
                emit(event, down = true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!touching) return false
                touching = false
                for (h in 0 until event.historySize) emit(event, down = true, history = h)
                emit(event, down = false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!touching) return false
                touching = false
                wm.stylusLeave(event.eventTime.toInt())
                return true
            }
        }
        return touching
    }
}

private val CAPTURED_BUTTONS =
    listOf(
        MotionEvent.BUTTON_PRIMARY to BTN_LEFT,
        MotionEvent.BUTTON_SECONDARY to BTN_RIGHT,
        MotionEvent.BUTTON_TERTIARY to BTN_MIDDLE,
        MotionEvent.BUTTON_BACK to BTN_SIDE,
        MotionEvent.BUTTON_FORWARD to BTN_EXTRA,
    )
