package dev.omalauncher

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.linux.AppOrientation
import dev.omalauncher.linux.LinuxApp
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.TextSize
import dev.omalauncher.wayland.XdgToplevel
import kotlinx.coroutines.delay

@Composable
internal fun WindowSettingsOverlay(
    runtime: Runtime,
    window: XdgToplevel,
    fades: Boolean,
    onKeyboard: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var hudPage by remember(open) { mutableStateOf(false) }
    BackHandler(open) { if (hudPage) hudPage = false else open = false }
    Box(Modifier.fillMaxSize()) {
        if (open) {
            Box(Modifier.fillMaxSize().focusProperties { canFocus = false }.clickable(interactionSource = null, indication = null) { open = false })
            Panel(Modifier.align(Alignment.CenterEnd)) {
                val app = runtime.appOf(window)
                if (hudPage && app != null) {
                    HudOptions(runtime, app) { hudPage = false }
                } else {
                    Option(stringResource(R.string.linux_window_keyboard), active = false) {
                        open = false
                        onKeyboard()
                    }
                    app?.let { AppOptions(runtime, window, it) { hudPage = true } }
                }
            }
        }
        EdgeHandle(fades && !open, Modifier.align(Alignment.CenterEnd)) { open = it ?: !open }
    }
}

@Composable
private fun Panel(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier
            .padding(vertical = 12.dp)
            .padding(end = HANDLE_REACH + 4.dp)
            .background(Palette.overlay, RoundedCornerShape(8.dp))
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
    ) { content() }
}

@Composable
private fun AppOptions(
    runtime: Runtime,
    window: XdgToplevel,
    app: LinuxApp,
    onHud: () -> Unit,
) {
    val display = runtime.linuxApps.displayOf(app)
    Option(stringResource(R.string.linux_window_auto), display.orientation == null) {
        runtime.linuxApps.setDisplay(app, display.copy(orientation = null))
    }
    Option(stringResource(R.string.linux_window_landscape), display.orientation == AppOrientation.LANDSCAPE) {
        runtime.linuxApps.setDisplay(app, display.copy(orientation = AppOrientation.LANDSCAPE))
    }
    Option(stringResource(R.string.linux_window_portrait), display.orientation == AppOrientation.PORTRAIT) {
        runtime.linuxApps.setDisplay(app, display.copy(orientation = AppOrientation.PORTRAIT))
    }
    Option(stringResource(R.string.linux_window_fullscreen), display.fullscreen) {
        runtime.linuxApps.setDisplay(app, display.copy(fullscreen = !display.fullscreen))
        runtime.wm.setFullscreen(window, !display.fullscreen)
    }
    Option(stringResource(R.string.linux_window_stretch), display.stretch) {
        runtime.linuxApps.setDisplay(app, display.copy(stretch = !display.stretch))
    }
    Option(stringResource(R.string.linux_window_game), display.game) {
        runtime.linuxApps.setDisplay(app, display.copy(game = !display.game))
    }
    if (runtime.floatingWindows) {
        val floating = runtime.linuxApps.floatingOf(app)
        Option(stringResource(R.string.linux_window_float), floating) {
            runtime.linuxApps.setDisplay(app, display.copy(floating = !floating))
        }
    }
    val pad = runtime.linuxApps.padOf(app)
    Option(stringResource(R.string.linux_window_pad), pad) {
        runtime.linuxApps.setDisplay(app, display.copy(pad = !pad))
    }
    Option("${stringResource(R.string.linux_window_stats)} ›", runtime.linuxApps.statsOf(app), onClick = onHud)
    val shaders = runtime.linuxApps.shadersOf(app)
    Option(stringResource(R.string.linux_window_shaders), shaders) {
        runtime.linuxApps.setDisplay(app, display.copy(shaders = !shaders))
    }
    if (runtime.fex.installed) {
        val cached = runtime.linuxApps.fexCacheOf(app)
        Option(stringResource(R.string.linux_window_fex_cache), cached) {
            runtime.linuxApps.setDisplay(app, display.copy(fexCache = !cached))
        }
        val fastX87 = runtime.linuxApps.fastX87Of(app)
        Option(stringResource(R.string.linux_window_fast_x87), fastX87, stringResource(R.string.linux_window_fast_x87_note)) {
            runtime.linuxApps.setDisplay(app, display.copy(fastX87 = !fastX87))
        }
        val fastMemory = runtime.linuxApps.fastMemoryOf(app)
        Option(stringResource(R.string.linux_window_fast_memory), fastMemory, stringResource(R.string.linux_window_fast_memory_note)) {
            runtime.linuxApps.setDisplay(app, display.copy(fastMemory = !fastMemory))
        }
    }
}

@Composable
private fun HudOptions(
    runtime: Runtime,
    app: LinuxApp,
    onBack: () -> Unit,
) {
    val display = runtime.linuxApps.displayOf(app)
    val shown = runtime.linuxApps.statsOf(app)
    Option("‹ ${stringResource(R.string.linux_window_stats)}", active = false, onClick = onBack)
    Option(stringResource(R.string.linux_window_stats_show), shown, stringResource(R.string.linux_window_stats_restart_note)) {
        runtime.linuxApps.setDisplay(app, display.copy(stats = !shown))
    }
    val hud = runtime.linuxApps.hud
    if (!hud.installed) return
    val size = remember(display.hudTextSize) { hud.textSize(display.hudTextSize) }
    val note = stringResource(R.string.linux_window_stats_text_size, size)
    Option(stringResource(R.string.linux_window_stats_bigger), active = false, note) {
        runtime.linuxApps.setDisplay(app, display.copy(hudTextSize = hud.resized(display.hudTextSize, 1)))
    }
    Option(stringResource(R.string.linux_window_stats_smaller), active = false, note) {
        runtime.linuxApps.setDisplay(app, display.copy(hudTextSize = hud.resized(display.hudTextSize, -1)))
    }
}

/** Android takes a swipe from the edge as back, unless the area is excluded. */
@Composable
private fun EdgeHandle(
    fades: Boolean,
    modifier: Modifier,
    onOpen: (open: Boolean?) -> Unit,
) {
    var faded by remember(fades) { mutableStateOf(false) }
    LaunchedEffect(fades) {
        if (!fades) return@LaunchedEffect
        delay(HANDLE_SHOWN_MS)
        faded = true
    }
    val alpha by animateFloatAsState(if (faded) FADED else 1f, label = "handle")
    val slide = rememberDraggableState { if (it != 0f) onOpen(it < 0) }
    Box(
        modifier
            .size(HANDLE_REACH, 112.dp)
            .systemGestureExclusion()
            .focusProperties { canFocus = false }
            .draggable(slide, Orientation.Horizontal)
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.linux_window_settings)) { onOpen(null) }
            .graphicsLayer { this.alpha = alpha }
            .padding(end = 3.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(Modifier.size(5.dp, 56.dp).border(1.dp, Palette.background, CircleShape).background(Palette.foreground, CircleShape))
    }
}

private val HANDLE_REACH = 20.dp
private const val HANDLE_SHOWN_MS = 3000L
private const val FADED = 0.2f

@Composable
private fun Option(
    label: String,
    active: Boolean,
    note: String? = null,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .focusProperties { canFocus = false }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        BasicText(label, style = Mono.copy(color = if (active) Palette.accent else Palette.foreground))
        if (note != null) BasicText(note, style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
    }
}
