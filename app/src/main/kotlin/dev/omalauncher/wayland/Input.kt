package dev.omalauncher.wayland

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

const val BTN_LEFT = 0x110
const val BTN_RIGHT = 0x111
const val BTN_MIDDLE = 0x112
const val BTN_SIDE = 0x113
const val BTN_EXTRA = 0x114

const val AXIS_SOURCE_WHEEL = 0
const val AXIS_SOURCE_FINGER = 1

private const val AXIS_VERTICAL = 0
private const val AXIS_HORIZONTAL = 1

class Input(
    private val server: WaylandServer,
) {
    private val keyboards = mutableListOf<KeyboardResource>()
    private var keymap: Keymap? = null

    val tablet = TabletInput(server, ::refreshCursor)

    var pointerFocus: Surface? = null
        private set(value) {
            field = value
            refreshCursor()
        }

    val cursorSurface: Surface? get() = tablet.focus ?: pointerFocus

    var cursor by mutableStateOf<CursorShape>(CursorShape.System)
        private set

    private fun refreshCursor() {
        cursor = cursorSurface?.client?.cursor ?: CursorShape.System
    }

    fun cursorChanged(client: Client) {
        if (cursorSurface?.client === client) cursor = client.cursor
    }

    var keyboardFocus: Surface? = null
        private set

    private var pointerX = 0f
    private var pointerY = 0f
    private var capturing: XdgToplevel? = null
    private var captured: PointerConstraint? = null
        set(value) {
            field = value
            showConfined()
        }

    var confined by mutableStateOf<SurfaceHit?>(null)
        private set

    private fun showConfined() {
        confined = captured?.takeIf { it.confines }?.let { SurfaceHit(it.surface, pointerX, pointerY) }
    }


    private val pressedKeys = linkedSetOf<Int>()
    private var depressedMods = 0
    private var lockedMods = 0

    private fun now() = SystemClock.uptimeMillis().toInt()

    fun setKeymap(path: String) {
        val file = File(path)
        keymap =
            try {
                Keymap(file.readText().trimEnd('\u0000'), file.resolveSibling("keymaps"))
            } catch (e: Exception) {
                Log.w("wl.input", "cannot load keymap $path", e)
                return
            }
        keyboards.forEach(::sendKeymap)
    }

    private fun sendKeymap(k: KeyboardResource) {
        val file = keymap?.file ?: return
        val fd = Native.openReadOnly(file.path)
        if (fd < 0) {
            Log.w("wl.input", "cannot open keymap $file: $fd")
            return
        }
        k.send(k.event(0).uint(1).fd(fd, close = true).uint(file.length().toInt()))
    }

    fun typeCodePoint(codePoint: Int) {
        val map = keymap ?: return
        val (code, changed) = map.slotFor(codePoint) ?: return
        if (changed) keyboards.forEach(::sendKeymap)
        key(code, true)
        key(code, false)
    }

    fun addKeyboard(k: KeyboardResource) {
        keyboards += k
        sendKeymap(k)
        // wl_keyboard: rate 0 disables client-side repeat. Under proot a client can stall long enough for
        // its repeat timer to fire many times before it sees the release.
        if (k.version >= 4) k.send(k.event(5).int(0).int(0))
        val focus = keyboardFocus
        if (focus != null && focus.client === k.client) {
            k.send(k.event(1).uint(server.nextSerial()).obj(focus.id).ints(IntArray(0)))
            sendModifiers(k)
        }
    }

    fun removeKeyboard(k: KeyboardResource) {
        keyboards -= k
    }

    private fun keyboardsOf(client: Client) = client.all(KeyboardResource::class.java)

    private fun textInputsOf(client: Client) = client.all(TextInput::class.java)

    fun addTextInput(t: TextInput) {
        val focus = keyboardFocus
        if (focus != null && focus.client === t.client) t.enter(focus)
    }

    fun textCursor(surface: Surface): IntArray? {
        if (keyboardFocus !== surface) return null
        return textInputsOf(surface.client).firstNotNullOfOrNull { it.cursor }
    }

    private fun pointersOf(client: Client) = client.all(PointerResource::class.java)

    fun setKeyboardFocus(surface: Surface?) {
        if (surface === keyboardFocus || surface?.destroyed == true) return
        // Android doesn't tell a window about keys released after it lost focus.
        pressedKeys.clear()
        depressedMods = 0
        keyboardFocus?.let { old ->
            textInputsOf(old.client).forEach { it.leave(old) }
            keyboardsOf(old.client).forEach { it.send(it.event(2).uint(server.nextSerial()).obj(old.id)) }
        }
        val previous = keyboardFocus
        keyboardFocus = surface
        surface?.let { s ->
            if (s.client !== previous?.client) server.selection.focusChanged(s.client)
            keyboardsOf(s.client).forEach {
                it.send(it.event(1).uint(server.nextSerial()).obj(s.id).ints(IntArray(0)))
                sendModifiers(it)
            }
            // foot expects the keyboard's enter first.
            textInputsOf(s.client).forEach { it.enter(s) }
        }
    }

    fun key(
        code: Int,
        pressed: Boolean,
    ) {
        if (pressed && !pressedKeys.add(code)) return
        if (!pressed && !pressedKeys.remove(code)) return
        val focus = keyboardFocus ?: return
        val serial = server.nextSerial()
        val time = now()
        keyboardsOf(focus.client).forEach {
            it.send(it.event(3).uint(serial).uint(time).uint(code).uint(if (pressed) 1 else 0))
        }
        val bit = Keys.modifierBit(code)
        if (bit != 0) {
            if (bit == MOD_LOCK) {
                if (pressed) lockedMods = lockedMods xor MOD_LOCK
            } else {
                depressedMods = pressedKeys.fold(0) { acc, k -> acc or (Keys.modifierBit(k).takeIf { it != MOD_LOCK } ?: 0) }
            }
            keyboardsOf(focus.client).forEach(::sendModifiers)
        }
    }

    fun keyRepeat(code: Int) {
        if (code !in pressedKeys) return
        val focus = keyboardFocus ?: return
        val serial = server.nextSerial()
        val time = now()
        keyboardsOf(focus.client).forEach { it.send(it.event(3).uint(serial).uint(time).uint(code).uint(1)) }
    }

    private fun sendModifiers(k: KeyboardResource) {
        k.send(k.event(4).uint(server.nextSerial()).uint(depressedMods).uint(0).uint(lockedMods).uint(0))
    }

    fun pointerMotion(
        surface: Surface?,
        x: Float,
        y: Float,
    ) {
        if (surface?.destroyed == true) return pointerMotion(null, 0f, 0f)
        captured?.let { if (surface == null || !it.confines) return }
        val dx = x - pointerX
        val dy = y - pointerY
        if (surface != null && surface === pointerFocus && dx == 0f && dy == 0f) return
        pointerX = x
        pointerY = y
        if (surface !== pointerFocus) {
            pointerFocus?.let { old ->
                pointersOf(old.client).forEach {
                    it.send(it.event(1).uint(server.nextSerial()).obj(old.id))
                    it.frame()
                }
            }
            pointerFocus = surface
            surface?.let { s ->
                pointersOf(s.client).forEach {
                    it.send(it.event(0).uint(server.nextSerial()).obj(s.id).fixed(x).fixed(y))
                    it.frame()
                }
            }
            return
        }
        val s = surface ?: return
        sendRelative(s.client, dx, dy)
        sendPosition(s, x, y)
    }

    private fun sendPosition(
        surface: Surface,
        x: Float,
        y: Float,
    ) {
        val time = now()
        pointersOf(surface.client).forEach {
            it.send(it.event(2).uint(time).fixed(x).fixed(y))
            it.frame()
        }
    }

    private fun sendRelative(
        client: Client,
        dx: Float,
        dy: Float,
    ) {
        val micros = System.nanoTime() / 1_000
        client.all(RelativePointerResource::class.java).forEach { it.motion(micros, dx, dy) }
    }

    fun setPointerCapture(
        window: XdgToplevel,
        has: Boolean,
    ) {
        capturing = window.takeIf { has }
        val next = if (has) server.constraints.firstOrNull { !it.spent && server.toplevelOf(it.surface) === window } else null
        if (next === captured) return
        captured?.let(::release)
        if (next == null) return
        if (pointerFocus !== next.surface) pointerMotion(next.surface, next.surface.width / 2f, next.surface.height / 2f)
        captured = next
        next.activate()
    }

    private fun release(constraint: PointerConstraint) {
        letGo(constraint)
        constraint.deactivate()
    }

    private fun letGo(constraint: PointerConstraint) {
        captured = null
        constraint.positionHint?.let { (x, y) ->
            pointerX = x
            pointerY = y
        }
    }

    fun constraintAdded(constraint: PointerConstraint) {
        val window = capturing ?: return
        if (captured == null && server.toplevelOf(constraint.surface) === window) setPointerCapture(window, true)
    }

    fun constraintGone(constraint: PointerConstraint) {
        if (captured === constraint) letGo(constraint)
    }

    fun capturedMotion(
        dx: Float,
        dy: Float,
    ) {
        val constraint = captured ?: return
        val surface = constraint.surface
        sendRelative(surface.client, dx, dy)
        if (!constraint.confines) return pointersOf(surface.client).forEach { it.frame() }
        val x = (pointerX + dx).coerceIn(0f, (surface.width - 1f).coerceAtLeast(0f))
        val y = (pointerY + dy).coerceIn(0f, (surface.height - 1f).coerceAtLeast(0f))
        if (constraint.region?.let { regionContains(it, x, y) } == false) return
        pointerX = x
        pointerY = y
        showConfined()
        sendPosition(surface, x, y)
    }

    fun pointerButton(
        button: Int,
        pressed: Boolean,
    ) {
        val s = pointerFocus ?: return
        val serial = server.nextSerial()
        val time = now()
        pointersOf(s.client).forEach {
            it.send(it.event(3).uint(serial).uint(time).uint(button).uint(if (pressed) 1 else 0))
            it.frame()
        }
    }

    fun pointerAxis(
        dx: Float,
        dy: Float,
        source: Int,
        stepsX: Int = 0,
        stepsY: Int = 0,
    ) {
        val s = pointerFocus ?: return
        val time = now()
        pointersOf(s.client).forEach { p ->
            if (p.version >= 5) p.send(p.event(6).uint(source))
            p.axis(time, AXIS_VERTICAL, dy, stepsY)
            p.axis(time, AXIS_HORIZONTAL, dx, stepsX)
            p.frame()
        }
    }

    private fun PointerResource.axis(
        time: Int,
        axis: Int,
        distance: Float,
        steps: Int,
    ) {
        if (distance == 0f) return
        if (version >= 5 && steps != 0) send(event(8).uint(axis).int(steps))
        send(event(4).uint(time).uint(axis).fixed(distance))
    }

    fun pointerAxisStop() {
        val s = pointerFocus ?: return
        val time = now()
        pointersOf(s.client).filter { it.version >= 5 }.forEach { p ->
            p.send(p.event(7).uint(time).uint(0))
            p.frame()
        }
    }

    private val touchFocus = HashMap<Int, Surface>()

    private fun touchesOf(client: Client) = client.all(TouchResource::class.java)

    fun wantsTouch(surface: Surface) = touchesOf(surface.client).isNotEmpty()

    fun touchDown(
        surface: Surface,
        id: Int,
        x: Float,
        y: Float,
    ) {
        if (surface.destroyed) return
        touchFocus[id] = surface
        val serial = server.nextSerial()
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(0).uint(serial).uint(time).obj(surface.id).int(id).fixed(x).fixed(y))
            it.send(it.event(3))
        }
    }

    fun touchMotion(
        id: Int,
        x: Float,
        y: Float,
    ) {
        val surface = touchFocus[id] ?: return
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(2).uint(time).int(id).fixed(x).fixed(y))
            it.send(it.event(3))
        }
    }

    fun touchUp(id: Int) {
        val surface = touchFocus.remove(id) ?: return
        val serial = server.nextSerial()
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(1).uint(serial).uint(time).int(id))
            it.send(it.event(3))
        }
    }

    fun surfaceDestroyed(surface: Surface) {
        tablet.surfaceDestroyed(surface, now())
        if (captured?.surface === surface) captured = null
        if (pointerFocus === surface) pointerFocus = null
        if (keyboardFocus === surface) keyboardFocus = null
        touchFocus.values.removeAll { it === surface }
    }
}
