package dev.omalauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.linux.AppOrientation
import dev.omalauncher.linux.matches
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.Mark
import dev.omalauncher.ui.Mono
import dev.omalauncher.wayland.XdgToplevel

@Composable
internal fun WindowSettingsOverlay(
    runtime: Runtime,
    window: XdgToplevel,
    modifier: Modifier = Modifier,
) {
    val app = runtime.linuxApps.apps.firstOrNull { it.matches(window.appId) } ?: return
    val display = runtime.linuxApps.displayOf(app)
    var open by remember { mutableStateOf(false) }
    Column(modifier.padding(12.dp), horizontalAlignment = Alignment.End) {
        if (open) {
            Column(Modifier.background(Palette.overlay, RoundedCornerShape(8.dp)).padding(vertical = 4.dp)) {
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
                if (runtime.fex.installed) {
                    val cached = runtime.linuxApps.fexCacheOf(app)
                    Option(stringResource(R.string.linux_window_fex_cache), cached) {
                        runtime.linuxApps.setDisplay(app, display.copy(fexCache = !cached))
                    }
                }
            }
        }
        Box(
            Modifier
                .padding(top = 8.dp)
                .size(40.dp)
                .background(Palette.overlay, CircleShape)
                .focusProperties { canFocus = false }
                .clickable(onClickLabel = stringResource(R.string.linux_window_settings)) { open = !open },
            contentAlignment = Alignment.Center,
        ) {
            Mark("⚙", "gear", Palette.foreground)
        }
    }
}

@Composable
private fun Option(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    BasicText(
        label,
        Modifier
            .focusProperties { canFocus = false }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        style = Mono.copy(color = if (active) Palette.accent else Palette.foreground),
    )
}
