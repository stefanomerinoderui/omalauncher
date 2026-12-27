package dev.omalauncher.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.core.graphics.scale
import dev.omalauncher.wayland.CursorShape
import dev.omalauncher.wayland.Surface
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.wayland.cursorScale
import kotlin.math.roundToInt

@Composable
fun Modifier.linuxCursor(
    server: WaylandServer,
    window: XdgToplevel,
): Modifier {
    val context = LocalContext.current
    val shape = server.input.cursor
    val icon =
        remember(shape) {
            when (shape) {
                CursorShape.System -> PointerIcon.Default
                CursorShape.Hidden -> PointerIcon(android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_NULL))
                is CursorShape.Picture -> {
                    val sized = shape.sized(server, window)
                    PointerIcon(android.view.PointerIcon.create(sized.bitmap, sized.hotspotX.toFloat(), sized.hotspotY.toFloat()))
                }
            }
        }
    return pointerHoverIcon(icon)
}

/** Android hides its own cursor while a window holds the mouse. */
@Composable
fun ConfinedCursor(
    server: WaylandServer,
    window: XdgToplevel,
) {
    val at = server.input.confined ?: return
    val shape = server.input.cursor as? CursorShape.Picture ?: return
    val layer = window.layerOf(at.surface) ?: return
    val sized = remember(shape) { shape.sized(server, window) }
    Image(
        remember(sized) { sized.bitmap.asImageBitmap() },
        contentDescription = null,
        modifier =
            Modifier.offset {
                IntOffset(
                    layer.x + (at.x * layer.scale).roundToInt() - sized.hotspotX,
                    layer.y + (at.y * layer.scaleY).roundToInt() - sized.hotspotY,
                )
            },
    )
}

private fun XdgToplevel.layerOf(surface: Surface?) = renderer?.scene?.firstOrNull { it.surface === surface }

private fun CursorShape.Picture.sized(
    server: WaylandServer,
    window: XdgToplevel,
): CursorShape.Picture {
    val windowScale = window.layerOf(server.input.cursorSurface)?.scale ?: 1f
    val scale = cursorScale(height, windowScale, server.output.scale)
    val sizedWidth = (width * scale).roundToInt().coerceAtLeast(1)
    val sizedHeight = (height * scale).roundToInt().coerceAtLeast(1)
    return CursorShape.Picture(
        bitmap.scale(sizedWidth, sizedHeight),
        sizedWidth,
        sizedHeight,
        (hotspotX * scale).roundToInt().coerceIn(0, sizedWidth - 1),
        (hotspotY * scale).roundToInt().coerceIn(0, sizedHeight - 1),
    )
}
