package dev.omalauncher.xwayland

import android.util.Log
import dev.omalauncher.wayland.ExternalToplevel
import dev.omalauncher.wayland.Geometry
import dev.omalauncher.wayland.XdgPopup
import dev.omalauncher.wayland.Size
import dev.omalauncher.wayland.Surface
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.XdgSurface
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.wayland.XwaylandHooks
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

private const val TAG = "xwm"

private const val DPI_BASE = 96
private const val ARROW_GLYPH = 68

private const val ATOM_STRING = 31
private const val ATOM_ATOM = 4
private const val ATOM_WINDOW = 33

private const val PROPERTY_SIZE = 1024

private const val COMPOSITE_MAJOR = 0
private const val COMPOSITE_MINOR = 4

class Xwm(
    private val server: WaylandServer,
    input: InputStream,
    output: OutputStream,
) : XwaylandHooks {
    private val connection = X11Connection(input, output)
    private val windows = HashMap<Int, XWindow>()
    private val surfaces = HashMap<Long, Surface>()
    private var lastActive: XWindow? = null
    private val searching = HashSet<Int>()
    private val covered = HashMap<Int, Int>()
    private var ownWindow = 0

    private lateinit var atoms: Atoms

    private class Atoms(
        val serial: Int,
        val protocols: Int,
        val deleteWindow: Int,
        val ping: Int,
        val netName: Int,
        val netState: Int,
        val netFullscreen: Int,
        val netHidden: Int,
        val resourceManager: Int,
        val check: Int,
        val supported: Int,
        val wmClass: Int,
        val netPid: Int,
        val findCovered: Int,
    )

    private inner class XWindow(
        val id: Int,
        var overrideRedirect: Boolean,
    ) : ExternalToplevel {
        var serial: Long? = null
        var mapRequested = false
        var surface: Surface? = null
        var toplevel: XdgToplevel? = null
        var popup: XdgPopup? = null
        var rect = Geometry(0, 0, 1, 1)
        var transientFor = 0
        var title = ""
        var wmClass = ""
        var canDelete = false
        var canPing = false
        var fixedSize: Size? = null
        override var minimumSize: Size? = null
        override var pid = 0

        override val ownSize get() = Size(rect.width, rect.height)

        var startsFullscreen = false

        override val program: Any get() = connection.setup.owner(id)

        override fun configure(
            width: Int,
            height: Int,
            active: Boolean,
            fullscreen: Boolean,
            suspended: Boolean,
        ) {
            if (active) lastActive = this
            runCatching {
                val size = fixedSize.takeUnless { fullscreen } ?: Size(width, height)
                connection.send(xConfigureWindow(id, XConfigure.X or XConfigure.Y or XConfigure.WIDTH or XConfigure.HEIGHT, 0, 0, size.width, size.height))
                val states = listOfNotNull(atoms.netFullscreen.takeIf { fullscreen }, atoms.netHidden.takeIf { suspended })
                connection.send(xChangeProperty(id, atoms.netState, ATOM_ATOM, 32, xBody(*states.toIntArray())))
            }.onFailure { Log.w(TAG, "configure $id failed", it) }
        }

        override fun close() {
            runCatching {
                if (canDelete) connection.send(xClientMessage(id, atoms.protocols, atoms.deleteWindow, 0)) else connection.send(xKillClient(id))
            }.onFailure { Log.w(TAG, "close $id failed", it) }
        }

        override fun ping(): Boolean =
            canPing &&
                runCatching { connection.send(xClientMessage(id, atoms.protocols, atoms.ping, 0, id)) }
                    .onFailure { Log.w(TAG, "ping $id failed", it) }
                    .isSuccess
    }

    fun start() {
        thread(name = "xwm", isDaemon = true) {
            try {
                run()
            } catch (e: EOFException) {
                Log.i(TAG, "xwayland disconnected")
            } catch (e: IOException) {
                Log.w(TAG, "xwm connection failed", e)
            } finally {
                synchronized(server) { windows.values.forEach(::forget) }
                server.xwayland = null
            }
        }
    }

    private fun run() {
        check(connection.connect()) { "xwayland refused the window manager" }
        atoms = internAtoms()
        becomeWindowManager()
        while (true) handle(connection.nextEvent())
    }

    private fun internAtoms() =
        Atoms(
            serial = connection.atom("WL_SURFACE_SERIAL"),
            protocols = connection.atom("WM_PROTOCOLS"),
            deleteWindow = connection.atom("WM_DELETE_WINDOW"),
            ping = connection.atom("_NET_WM_PING"),
            netName = connection.atom("_NET_WM_NAME"),
            netState = connection.atom("_NET_WM_STATE"),
            netFullscreen = connection.atom("_NET_WM_STATE_FULLSCREEN"),
            netHidden = connection.atom("_NET_WM_STATE_HIDDEN"),
            resourceManager = connection.atom("RESOURCE_MANAGER"),
            check = connection.atom("_NET_SUPPORTING_WM_CHECK"),
            supported = connection.atom("_NET_SUPPORTED"),
            wmClass = connection.atom("WM_CLASS"),
            netPid = connection.atom("_NET_WM_PID"),
            findCovered = connection.atom("_OMALAUNCHER_FIND_COVERED"),
        )

    private fun becomeWindowManager() {
        val root = connection.setup.root
        connection.send(xChangeEventMask(root, XMask.SUBSTRUCTURE_REDIRECT or XMask.SUBSTRUCTURE_NOTIFY))
        val composite = checkNotNull(connection.extension("Composite")) { "Xwayland has no Composite extension" }
        connection.request(xCompositeQueryVersion(composite, COMPOSITE_MAJOR, COMPOSITE_MINOR))
        connection.send(xCompositeRedirectSubwindows(composite, root))
        val check = connection.newId()
        connection.send(xCreateWindow(check, root))
        val checkId = xBody(check)
        connection.send(xChangeProperty(root, atoms.check, ATOM_WINDOW, 32, checkId))
        connection.send(xChangeProperty(check, atoms.check, ATOM_WINDOW, 32, checkId))
        connection.send(xChangeProperty(root, atoms.supported, ATOM_ATOM, 32, xBody(atoms.check, atoms.netName, atoms.ping, atoms.netState, atoms.netFullscreen, atoms.netHidden)))
        ownWindow = check
        showArrow(root)
        val dpi = DPI_BASE * server.output.scale
        connection.send(xChangeProperty(root, atoms.resourceManager, ATOM_STRING, 8, "Xft.dpi: $dpi\n".toByteArray()))
    }

    private fun showArrow(root: Int) {
        val font = connection.newId()
        val cursor = connection.newId()
        connection.send(xOpenFont(font, "cursor"))
        connection.send(xCreateGlyphCursor(cursor, font, ARROW_GLYPH))
        connection.send(xSetCursor(root, cursor))
    }

    private fun handle(event: XEvent) {
        when (event.type) {
            XEventType.CREATE_NOTIFY -> created(event)
            XEventType.CONFIGURE_NOTIFY -> configured(event)
            XEventType.MAP_REQUEST -> mapRequest(event.u32(8))
            XEventType.CONFIGURE_REQUEST -> configureRequest(event)
            XEventType.CLIENT_MESSAGE -> clientMessage(event)
            XEventType.PROPERTY_NOTIFY -> synchronized(server) { windows[event.u32(4)] }?.let { refresh(it) }
            XEventType.UNMAP_NOTIFY -> unmapped(event.u32(8))
            XEventType.MAP_NOTIFY -> mapped(event.u32(8), event.u8(12) != 0)
            XEventType.DESTROY_NOTIFY -> synchronized(server) { windows.remove(event.u32(8))?.let(::forget) }
        }
    }

    private fun created(event: XEvent) {
        val window = XWindow(event.u32(8), event.u8(22) != 0)
        window.rect = createdRect(event)
        synchronized(server) { windows[window.id] = window }
    }

    private fun configured(event: XEvent) {
        synchronized(server) {
            val window = windows[event.u32(8)] ?: return
            window.rect = configuredRect(event)
            window.popup?.move(window.rect)
        }
    }

    private fun unmapped(id: Int) {
        synchronized(server) {
            val window = windows[id] ?: return
            forget(window)
            window.serial = null
            window.mapRequested = false
        }
    }

    private fun mapped(
        id: Int,
        overrideRedirect: Boolean,
    ) {
        if (!overrideRedirect) return
        synchronized(server) {
            val window = windows.getOrPut(id) { XWindow(id, true) }
            window.overrideRedirect = true
            attach(window)
        }
    }

    private fun mapRequest(id: Int) {
        val window = synchronized(server) { windows.getOrPut(id) { XWindow(id, false) } }
        connection.send(xChangeEventMask(id, XMask.PROPERTY_CHANGE))
        refresh(window)
        window.startsFullscreen = connection.property(id, atoms.netState)?.contains(atoms.netFullscreen) == true
        connection.send(xMapWindow(id))
        synchronized(server) {
            window.overrideRedirect = false
            window.mapRequested = true
            attach(window)
        }
    }

    private fun configureRequest(event: XEvent) {
        val mask = event.u16(26)
        val values = ArrayList<Int>()
        val geometry = intArrayOf(event.i16(16), event.i16(18), event.u16(20), event.u16(22), event.u16(24))
        val bits = intArrayOf(XConfigure.X, XConfigure.Y, XConfigure.WIDTH, XConfigure.HEIGHT, XConfigure.BORDER_WIDTH)
        var granted = 0
        for (i in bits.indices) {
            if (mask and bits[i] == 0) continue
            granted = granted or bits[i]
            values += geometry[i]
        }
        val id = event.u32(8)
        connection.send(xConfigureWindow(id, granted, *values.toIntArray()))
        val asked = configuredRect(event)
        val unchanged = synchronized(server) { windows[id]?.rect == asked }
        if (unchanged) connection.send(xConfigureNotify(id, asked, borderWidth = event.u16(24)))
    }

    private fun clientMessage(event: XEvent) {
        if (event.u32(8) == atoms.protocols) return ponged(event)
        if (event.u32(8) == atoms.netState) return stateRequested(event)
        if (event.u32(8) == atoms.findCovered) return findCovered(event.u32(12))
        if (event.u32(8) != atoms.serial) return
        synchronized(server) {
            val window = windows.getOrPut(event.u32(4)) { XWindow(event.u32(4), false) }
            window.serial = (event.u32(12).toLong() and 0xffffffffL) or ((event.u32(16).toLong() and 0xffffffffL) shl 32)
            attach(window)
        }
    }

    private fun stateRequested(event: XEvent) {
        synchronized(server) {
            val toplevel = windows[event.u32(4)]?.toplevel ?: return
            val wanted = requestedState(event, atoms.netFullscreen, toplevel.fullscreen)
            if (wanted == toplevel.fullscreen) return
            toplevel.requestFullscreen(wanted)
            server.windowManager.toplevelLimitsChanged(toplevel)
        }
    }

    private fun ponged(event: XEvent) {
        val id = pongedWindow(event, atoms.ping) ?: return
        synchronized(server) { windows[id]?.toplevel?.ponged() }
    }

    private fun refresh(window: XWindow) {
        val title = connection.property(window.id, atoms.netName, PROPERTY_SIZE)?.text()
            ?: connection.property(window.id, ATOM_WM_NAME, PROPERTY_SIZE)?.text()
            ?: ""
        val wmClass = connection.property(window.id, atoms.wmClass, PROPERTY_SIZE)?.text()?.split('\u0000')?.filter { it.isNotEmpty() }?.lastOrNull().orEmpty()
        val protocols = connection.property(window.id, atoms.protocols, PROPERTY_SIZE)
        val transientFor = connection.property(window.id, ATOM_WM_TRANSIENT_FOR)?.takeIf { it.count > 0 }?.u32(0) ?: 0
        val pid = connection.property(window.id, atoms.netPid)?.takeIf { it.count > 0 }?.u32(0) ?: 0
        val hints = connection.property(window.id, ATOM_WM_NORMAL_HINTS)
        val fixedSize = hints?.let(::fixedSizeOf)
        val minimumSize = hints?.let(::minimumSizeOf)?.takeIf { fixedSize == null }
        synchronized(server) {
            window.transientFor = transientFor
            window.pid = pid
            val limitsChanged = window.fixedSize != fixedSize || window.minimumSize != minimumSize
            window.fixedSize = fixedSize
            window.minimumSize = minimumSize
            window.title = title
            window.wmClass = wmClass
            window.canDelete = protocols?.contains(atoms.deleteWindow) == true
            window.canPing = protocols?.contains(atoms.ping) == true
            window.toplevel?.describe(title, wmClass)
            if (limitsChanged) window.toplevel?.let(server.windowManager::toplevelLimitsChanged)
        }
    }

    override fun surfaceSerial(
        surface: Surface,
        serial: Long,
    ) {
        surfaces[serial] = surface
        windows.values.firstOrNull { it.serial == serial }?.let(::attach)
    }

    override fun surfaceOf(windowId: Int): Surface? =
        synchronized(server) {
            surfaceOfManaged(windowId) ?: covered.remove(windowId)?.let(::surfaceOfManaged) ?: run {
                askForCovered(windowId)
                null
            }
        }

    private fun surfaceOfManaged(id: Int): Surface? = windows[id]?.surface?.takeUnless { it.destroyed }

    private fun askForCovered(id: Int) {
        if (ownWindow == 0 || !searching.add(id)) return
        runCatching { connection.send(xClientMessage(ownWindow, atoms.findCovered, id)) }
            .onFailure { Log.w(TAG, "search for the window around $id failed", it) }
    }

    private fun findCovered(id: Int) {
        val found = coveredWindow(id, { synchronized(server) { surfaceOfManaged(it) != null } }, connection::parent, connection::geometry)
        synchronized(server) {
            if (searching.remove(id) && found != null) covered[id] = found
        }
    }

    override fun isUnmapped(windowId: Int): Boolean =
        synchronized(server) {
            windows[windowId]?.let { !it.mapRequested && !it.overrideRedirect && it.surface == null } ?: false
        }

    private fun attach(window: XWindow) {
        if (window.toplevel != null || window.popup != null) return
        if (window.overrideRedirect) attachPopup(window) else if (window.mapRequested) attachToplevel(window)
    }

    private fun attachToplevel(window: XWindow) {
        val surface = window.serial?.let { surfaces.remove(it) } ?: return
        window.surface = surface
        val xdg = XdgSurface(surface.client, 0, 1, surface)
        val toplevel = XdgToplevel(surface.client, 0, 1, xdg)
        toplevel.external = window
        toplevel.describe(window.title, window.wmClass)
        xdg.toplevel = toplevel
        window.toplevel = toplevel
        toplevel.requestFullscreen(window.startsFullscreen)
        lastActive = window
        if (surface.hasContent) xdg.onCommit()
    }

    private fun attachPopup(window: XWindow) {
        val parent = (windows[window.transientFor]?.toplevel ?: lastActive?.toplevel) ?: return
        val surface = window.serial?.let { surfaces.remove(it) } ?: return
        window.surface = surface
        val xdg = XdgSurface(surface.client, 0, 1, surface)
        val popup = XdgPopup(surface.client, 0, 1, xdg, parent.xdg, window.rect)
        popup.external = true
        xdg.popup = popup
        window.popup = popup
        xdg.onCommit()
        if (surface.hasContent) xdg.onCommit()
    }

    private fun forget(window: XWindow) {
        window.toplevel?.let { toplevel ->
            server.windowManager.toplevelDestroyed(toplevel)
            toplevel.xdg.onDestroy()
        }
        window.popup?.let { popup ->
            popup.onDestroy()
            popup.xdg.onDestroy()
        }
        window.toplevel = null
        window.popup = null
        window.surface = null
        if (lastActive === window) lastActive = null
    }

    private companion object {
        const val ATOM_WM_NAME = 39
        const val ATOM_WM_NORMAL_HINTS = 40
        const val ATOM_WM_TRANSIENT_FOR = 68
    }
}

private const val MAX_WINDOW_DEPTH = 8

internal fun coveredWindow(
    id: Int,
    managed: (Int) -> Boolean,
    parentOf: (Int) -> Int?,
    geometryOf: (Int) -> Geometry?,
): Int? {
    val inner = geometryOf(id) ?: return null
    var x = inner.x
    var y = inner.y
    var current = id
    repeat(MAX_WINDOW_DEPTH) {
        current = parentOf(current)?.takeIf { it != 0 } ?: return null
        val outer = geometryOf(current) ?: return null
        if (managed(current)) return current.takeIf { x == 0 && y == 0 && inner.width == outer.width && inner.height == outer.height }
        x += outer.x
        y += outer.y
    }
    return null
}

private const val HINT_MIN_SIZE = 0x10
private const val HINT_MAX_SIZE = 0x20
private const val MAX_MINIMUM = 8192

internal fun minimumSizeOf(hints: XProperty): Size? {
    if (hints.format != 32 || hints.count < 7 || hints.u32(0) and HINT_MIN_SIZE == 0) return null
    return Size(hints.u32(5), hints.u32(6)).takeIf { it.width in 1..MAX_MINIMUM && it.height in 1..MAX_MINIMUM }
}

internal fun fixedSizeOf(hints: XProperty): Size? {
    if (hints.format != 32 || hints.count < 9) return null
    val limits = HINT_MIN_SIZE or HINT_MAX_SIZE
    if (hints.u32(0) and limits != limits) return null
    val (minWidth, minHeight, maxWidth, maxHeight) = (5..8).map(hints::u32)
    return Size(minWidth, minHeight).takeIf { minWidth > 0 && minHeight > 0 && minWidth == maxWidth && minHeight == maxHeight }
}

private fun XProperty.contains(atom: Int) = (0 until count).any { u32(it) == atom }

internal fun requestedState(
    event: XEvent,
    state: Int,
    now: Boolean,
): Boolean {
    if (event.u32(16) != state && event.u32(20) != state) return now
    return when (event.u32(12)) {
        STATE_REMOVE -> false
        STATE_ADD -> true
        else -> !now
    }
}

private const val STATE_REMOVE = 0
private const val STATE_ADD = 1

internal fun pongedWindow(
    event: XEvent,
    ping: Int,
): Int? = if (event.u32(12) == ping) event.u32(20) else null

internal fun createdRect(event: XEvent) = Geometry(event.i16(12), event.i16(14), event.u16(16), event.u16(18))

internal fun configuredRect(event: XEvent) = Geometry(event.i16(16), event.i16(18), event.u16(20), event.u16(22))
