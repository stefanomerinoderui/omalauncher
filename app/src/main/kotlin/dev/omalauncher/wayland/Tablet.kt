package dev.omalauncher.wayland

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

const val TABLET_TOOL_PEN = 0x140
const val TABLET_TOOL_ERASER = 0x141

const val BTN_STYLUS = 0x14b
const val BTN_STYLUS2 = 0x14c

const val STYLUS_BUTTON_PRIMARY = 1
const val STYLUS_BUTTON_SECONDARY = 2

private const val CAP_TILT = 1
private const val CAP_PRESSURE = 2
private const val CAP_DISTANCE = 3

private const val TABLET_VID = 0x2d1f
private const val TABLET_PID = 0x0001
private const val AXIS_MAX = 65535f

internal fun stylusTiltDegrees(
    tiltRadians: Float,
    orientationRadians: Float,
): Pair<Float, Float> {
    if (tiltRadians <= 0f) return 0f to 0f
    val s = sin(tiltRadians.toDouble())
    val sinX = (-sin(orientationRadians.toDouble()) * s).coerceIn(-1.0, 1.0)
    val sinY = (cos(orientationRadians.toDouble()) * s).coerceIn(-1.0, 1.0)
    return (asin(sinX) * 180.0 / PI).toFloat() to (asin(sinY) * 180.0 / PI).toFloat()
}

class TabletManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_tablet_manager_v2"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                val newId = args.newId()
                args.obj()
                client.register(TabletSeatResource(client, newId, version))
            }
            1 -> destroy()
        }
    }
}

class TabletSeatResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_tablet_seat_v2"

    private var tablet: TabletDeviceResource? = null
    private var pen: TabletToolResource? = null
    private var eraser: TabletToolResource? = null

    fun ensureTool(isEraser: Boolean): Pair<TabletDeviceResource, TabletToolResource> {
        val dev =
            tablet ?: client.register(TabletDeviceResource(client, client.newServerId(), version)).also { created ->
                tablet = created
                send(event(0).uint(created.id))
                created.send(created.event(0).string("Omalauncher Stylus"))
                created.send(created.event(1).uint(TABLET_VID).uint(TABLET_PID))
                created.send(created.event(3))
            }
        val existing = if (isEraser) eraser else pen
        val tool =
            existing ?: client.register(
                TabletToolResource(client, client.newServerId(), version, if (isEraser) TABLET_TOOL_ERASER else TABLET_TOOL_PEN),
            ).also { created ->
                if (isEraser) eraser = created else pen = created
                send(event(1).uint(created.id))
                created.send(created.event(0).uint(created.toolType))
                created.send(created.event(3).uint(CAP_TILT))
                created.send(created.event(3).uint(CAP_PRESSURE))
                created.send(created.event(3).uint(CAP_DISTANCE))
                created.send(created.event(4))
            }
        return dev to tool
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

class TabletDeviceResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_tablet_v2"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

class TabletToolResource(
    client: Client,
    id: Int,
    version: Int,
    val toolType: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_tablet_tool_v2"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                args.uint()
                val surface = args.obj().takeIf { it != 0 }?.let { client.get<Surface>(it) }
                val hx = args.int()
                val hy = args.int()
                if (client.server.input.tablet.focus?.client === client) client.setCursor(surface, hx, hy)
            }
            1 -> destroy()
        }
    }
}

class TabletInput(
    private val server: WaylandServer,
    private val onFocusChanged: () -> Unit = {},
) {
    var focus: Surface? = null
        private set

    private var activeEraser = false
    private var tipDown = false
    private var pressedButtons = 0

    fun wantsTablet(surface: Surface): Boolean = surface.client.all(TabletSeatResource::class.java).isNotEmpty()

    fun sample(
        surface: Surface?,
        eraser: Boolean,
        down: Boolean,
        x: Float,
        y: Float,
        pressure: Float,
        distance: Float,
        tiltX: Float,
        tiltY: Float,
        buttons: Int,
        timeMs: Int,
    ) {
        if (surface == null || surface.destroyed || !wantsTablet(surface)) {
            leave(timeMs)
            return
        }
        if (surface !== focus || eraser != activeEraser) {
            leave(timeMs)
            focus = surface
            activeEraser = eraser
            onFocusChanged()
            val serial = server.nextSerial()
            for (seat in surface.client.all(TabletSeatResource::class.java)) {
                val (dev, tool) = seat.ensureTool(eraser)
                tool.send(tool.event(6).uint(serial).obj(dev.id).obj(surface.id))
            }
        }
        val seats = surface.client.all(TabletSeatResource::class.java)
        val downChanged = down != tipDown
        val downSerial = if (down && downChanged) server.nextSerial() else 0
        val pVal = (pressure.coerceIn(0f, 1f) * AXIS_MAX).roundToInt().let { if (down && it == 0) 1 else it }
        val dVal = (distance.coerceIn(0f, 1f) * AXIS_MAX).roundToInt()
        val buttonChanges = ArrayList<Triple<Int, Int, Int>>(2)
        for ((bit, code) in STYLUS_BUTTONS) {
            if (buttons and bit != pressedButtons and bit) {
                buttonChanges += Triple(server.nextSerial(), code, if (buttons and bit != 0) 1 else 0)
            }
        }
        for (seat in seats) {
            val (_, tool) = seat.ensureTool(eraser)
            tool.send(tool.event(10).fixed(x).fixed(y))
            if (down) {
                if (downChanged) tool.send(tool.event(8).uint(downSerial))
                tool.send(tool.event(11).uint(pVal))
            } else {
                if (downChanged) tool.send(tool.event(9))
                tool.send(tool.event(12).uint(dVal))
            }
            tool.send(tool.event(13).fixed(tiltX).fixed(tiltY))
            for ((serial, code, state) in buttonChanges) {
                tool.send(tool.event(17).uint(serial).uint(code).uint(state))
            }
            tool.send(tool.event(18).uint(timeMs))
        }
        tipDown = down
        pressedButtons = buttons
    }

    fun leave(timeMs: Int) {
        val old = focus ?: return
        val wasEraser = activeEraser
        val wasDown = tipDown
        val wasButtons = pressedButtons
        focus = null
        tipDown = false
        pressedButtons = 0
        onFocusChanged()
        if (!old.client.alive) return
        val releases = ArrayList<Pair<Int, Int>>(2)
        for ((bit, code) in STYLUS_BUTTONS) {
            if (wasButtons and bit != 0) releases += server.nextSerial() to code
        }
        for (seat in old.client.all(TabletSeatResource::class.java)) {
            val (_, tool) = seat.ensureTool(wasEraser)
            if (wasDown) tool.send(tool.event(9))
            for ((serial, code) in releases) tool.send(tool.event(17).uint(serial).uint(code).uint(0))
            tool.send(tool.event(7))
            tool.send(tool.event(18).uint(timeMs))
        }
    }

    fun surfaceDestroyed(
        surface: Surface,
        timeMs: Int,
    ) {
        if (focus === surface) leave(timeMs)
    }

    private companion object {
        val STYLUS_BUTTONS =
            listOf(
                STYLUS_BUTTON_PRIMARY to BTN_STYLUS,
                STYLUS_BUTTON_SECONDARY to BTN_STYLUS2,
            )
    }
}
