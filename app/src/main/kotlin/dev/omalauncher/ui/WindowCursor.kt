package dev.omalauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
                is CursorShape.Named -> PointerIcon(android.view.PointerIcon.getSystemIcon(context, shape.pointerIconType))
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
    val layer = window.layerOf(at.surface) ?: return
    val shape = server.input.cursor
    if (shape is CursorShape.Named) ArrowCursor(layer.x + (at.x * layer.scale).roundToInt(), layer.y + (at.y * layer.scaleY).roundToInt())
    if (shape !is CursorShape.Picture) return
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

@Composable
private fun ArrowCursor(
    x: Int,
    y: Int,
) {
    Canvas(Modifier.offset { IntOffset(x, y) }.size(ARROW_WIDTH.dp, ARROW_HEIGHT.dp)) {
        val arrow =
            Path().apply {
                ARROW.forEachIndexed { i, (px, py) -> if (i == 0) moveTo(px.dp.toPx(), py.dp.toPx()) else lineTo(px.dp.toPx(), py.dp.toPx()) }
                close()
            }
        drawPath(arrow, Color.Black)
        drawPath(arrow, Color.White, style = Stroke(1.dp.toPx()))
    }
}

private const val ARROW_WIDTH = 12
private const val ARROW_HEIGHT = 19
private val ARROW = listOf(0f to 0f, 0f to 16f, 3.8f to 12.5f, 6.4f to 18.4f, 8.8f to 17.3f, 6.3f to 11.6f, 11.4f to 11.4f)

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
