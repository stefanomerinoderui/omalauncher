package dev.omalauncher.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import dev.omalauncher.linux.GamepadBridge
import dev.omalauncher.theme.Palette
import kotlin.math.roundToInt

private enum class PadButton(
    val keyCode: Int,
    val label: String,
) {
    A(KeyEvent.KEYCODE_BUTTON_A, "A"),
    B(KeyEvent.KEYCODE_BUTTON_B, "B"),
    X(KeyEvent.KEYCODE_BUTTON_X, "X"),
    Y(KeyEvent.KEYCODE_BUTTON_Y, "Y"),
    UP(KeyEvent.KEYCODE_DPAD_UP, "↑"),
    DOWN(KeyEvent.KEYCODE_DPAD_DOWN, "↓"),
    LEFT(KeyEvent.KEYCODE_DPAD_LEFT, "←"),
    RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT, "→"),
    L1(KeyEvent.KEYCODE_BUTTON_L1, "LB"),
    R1(KeyEvent.KEYCODE_BUTTON_R1, "RB"),
    L2(KeyEvent.KEYCODE_BUTTON_L2, "LT"),
    R2(KeyEvent.KEYCODE_BUTTON_R2, "RT"),
    L3(KeyEvent.KEYCODE_BUTTON_THUMBL, "L3"),
    R3(KeyEvent.KEYCODE_BUTTON_THUMBR, "R3"),
    VIEW(KeyEvent.KEYCODE_BUTTON_SELECT, "⧉"),
    GUIDE(KeyEvent.KEYCODE_BUTTON_MODE, "◆"),
    MENU(KeyEvent.KEYCODE_BUTTON_START, "≡"),
}

private val FACE = ButtonCross(left = PadButton.X, up = PadButton.Y, right = PadButton.B, down = PadButton.A)
private val ARROWS = ButtonCross(left = PadButton.LEFT, up = PadButton.UP, right = PadButton.RIGHT, down = PadButton.DOWN)

@Composable
internal fun ScreenPad(gamepad: GamepadBridge) {
    DisposableEffect(gamepad) { onDispose(gamepad::releaseScreen) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp).alpha(PAD_ALPHA)) {
        val wide = maxWidth >= 560.dp
        val cluster = minOf(maxWidth / if (wide) 5 else 3, maxHeight / if (wide) 2.8f else 5f).coerceIn(72.dp, 148.dp)
        val button = (cluster * 0.36f).coerceAtLeast(36.dp)
        Shoulders(gamepad, button, Alignment.TopStart, PadButton.L2, PadButton.L1, PadButton.L3)
        Shoulders(gamepad, button, Alignment.TopEnd, PadButton.R3, PadButton.R1, PadButton.R2)
        Middle(gamepad, button, below = if (wide) 0.dp else button + 12.dp)
        Pair(
            Alignment.BottomStart,
            wide,
            outer = { Stick(cluster) { gamepad.leftStick(it.x, it.y) } },
            inner = { Cross(gamepad, ARROWS, cluster) },
        )
        Pair(
            Alignment.BottomEnd,
            wide,
            outer = { Cross(gamepad, FACE, cluster) },
            inner = { Stick(cluster) { gamepad.rightStick(it.x, it.y) } },
        )
    }
}

@Composable
private fun BoxScope.Shoulders(
    gamepad: GamepadBridge,
    size: Dp,
    corner: Alignment,
    vararg buttons: PadButton,
) {
    Row(Modifier.align(corner), Arrangement.spacedBy(8.dp)) {
        for (button in buttons) Single(gamepad, button, size)
    }
}

@Composable
private fun BoxScope.Middle(
    gamepad: GamepadBridge,
    size: Dp,
    below: Dp,
) {
    Row(Modifier.align(Alignment.TopCenter).padding(top = below), Arrangement.spacedBy(8.dp)) {
        for (button in listOf(PadButton.VIEW, PadButton.GUIDE, PadButton.MENU)) Single(gamepad, button, size)
    }
}

@Composable
private fun BoxScope.Pair(
    corner: Alignment,
    wide: Boolean,
    outer: @Composable () -> Unit,
    inner: @Composable () -> Unit,
) {
    val spacing = Arrangement.spacedBy(12.dp)
    if (!wide) {
        Column(Modifier.align(corner), spacing) {
            outer()
            inner()
        }
        return
    }
    Row(Modifier.align(corner), spacing, Alignment.Bottom) {
        if (corner == Alignment.BottomStart) outer()
        inner()
        if (corner == Alignment.BottomEnd) outer()
    }
}

@Composable
private fun Single(
    gamepad: GamepadBridge,
    button: PadButton,
    size: Dp,
) {
    var down by remember { mutableStateOf(false) }
    Key(
        button,
        down,
        size,
        Modifier.systemGestureExclusion().trackTouch { at ->
            down = at != null
            gamepad.screenButton(button.keyCode, down)
        },
    )
}

@Composable
private fun Cross(
    gamepad: GamepadBridge,
    cross: ButtonCross<PadButton>,
    size: Dp,
) {
    var held by remember { mutableStateOf(emptySet<PadButton>()) }
    val key = size * 0.36f
    Box(
        Modifier.size(size).systemGestureExclusion().trackTouch { at ->
            val next = at?.let { cross.at(it.x, it.y, this.size.width / 2f) }.orEmpty()
            for (button in held - next) gamepad.screenButton(button.keyCode, false)
            for (button in next - held) gamepad.screenButton(button.keyCode, true)
            held = next
        },
    ) {
        Key(cross.left, cross.left in held, key, Modifier.align(Alignment.CenterStart))
        Key(cross.up, cross.up in held, key, Modifier.align(Alignment.TopCenter))
        Key(cross.right, cross.right in held, key, Modifier.align(Alignment.CenterEnd))
        Key(cross.down, cross.down in held, key, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Stick(
    size: Dp,
    onMove: (StickPosition) -> Unit,
) {
    var position by remember { mutableStateOf(StickPosition()) }
    Box(
        Modifier
            .size(size)
            .systemGestureExclusion()
            .trackTouch { at ->
                position = at?.let { stickPosition(it.x, it.y, this.size.width * STICK_REACH) } ?: StickPosition()
                onMove(position)
            }.border(1.dp, Palette.foreground, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .offset {
                    val reach = size.toPx() * STICK_REACH
                    IntOffset((position.x * reach).roundToInt(), (position.y * reach).roundToInt())
                }.size(size * 0.4f)
                .background(Palette.foreground, CircleShape),
        )
    }
}

@Composable
private fun Key(
    button: PadButton,
    down: Boolean,
    size: Dp,
    modifier: Modifier,
) {
    Box(
        modifier
            .size(size)
            .background(if (down) Palette.accent else Palette.overlay, CircleShape)
            .border(1.dp, Palette.foreground, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(button.label, style = Mono.copy(color = if (down) Palette.background else Palette.foreground))
    }
}

private fun Modifier.trackTouch(onTouch: PointerInputScope.(fromCenter: Offset?) -> Unit): Modifier =
    pointerInput(Unit) {
        val scope = this
        awaitEachGesture {
            val center = scope.size.center.toOffset()
            val finger = awaitFirstDown().also { it.consume() }
            try {
                scope.onTouch(finger.position - center)
                do {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == finger.id } ?: break
                    change.consume()
                    if (change.pressed) scope.onTouch(change.position - center)
                } while (change.pressed)
            } finally {
                scope.onTouch(null)
            }
        }
    }

private const val PAD_ALPHA = 0.5f
private const val STICK_REACH = 0.3f
