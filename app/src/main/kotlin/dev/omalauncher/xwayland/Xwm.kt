package dev.omalauncher.xwayland

import android.util.Log
import dev.omalauncher.wayland.ExternalToplevel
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

    private lateinit var atoms: Atoms

    private class Atoms(
        val serial: Int,
        val protocols: Int,
        val deleteWindow: Int,
        val netName: Int,
        val utf8: Int,
        val netState: Int,
        val netFullscreen: Int,
        val resourceManager: Int,
        val supported: Int,
        val check: Int,
        val wmClass: Int,
    )

    private inner class XWindow(
        val id: Int,
        val overrideRedirect: Boolean,
    ) : ExternalToplevel {
        var serial: Long? = null
        var mapRequested = false
        var toplevel: XdgToplevel? = null
        var title = ""
        var wmClass = ""
        var canDelete = false

        override fun configure(
            width: Int,
            height: Int,
            active: Boolean,
            fullscreen: Boolean,
        ) {
            runCatching {
                connection.send(xConfigureWindow(id, XConfigure.X or XConfigure.Y or XConfigure.WIDTH or XConfigure.HEIGHT, 0, 0, width, height))
                val state = if (fullscreen) byteArrayOf(atoms.netFullscreen.toByte(), (atoms.netFullscreen shr 8).toByte(), (atoms.netFullscreen shr 16).toByte(), (atoms.netFullscreen shr 24).toByte()) else ByteArray(0)
                connection.send(xChangeProperty(id, atoms.netState, ATOM_ATOM, 32, state))
            }.onFailure { Log.w(TAG, "configure $id failed", it) }
        }

        override fun close() {
            runCatching {
                if (canDelete) connection.send(xClientMessage(id, atoms.protocols, atoms.deleteWindow, 0)) else connection.send(xKillClient(id))
            }.onFailure { Log.w(TAG, "close $id failed", it) }
        }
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
            netName = connection.atom("_NET_WM_NAME"),
            utf8 = connection.atom("UTF8_STRING"),
            netState = connection.atom("_NET_WM_STATE"),
            netFullscreen = connection.atom("_NET_WM_STATE_FULLSCREEN"),
            resourceManager = connection.atom("RESOURCE_MANAGER"),
            supported = connection.atom("_NET_SUPPORTED"),
            check = connection.atom("_NET_SUPPORTING_WM_CHECK"),
            wmClass = connection.atom("WM_CLASS"),
        )

    private fun becomeWindowManager() {
        val root = connection.setup.root
        connection.send(xChangeEventMask(root, XMask.SUBSTRUCTURE_REDIRECT or XMask.SUBSTRUCTURE_NOTIFY))
        val composite = checkNotNull(connection.extension("Composite")) { "Xwayland has no Composite extension" }
        connection.request(xCompositeQueryVersion(composite, COMPOSITE_MAJOR, COMPOSITE_MINOR))
        connection.send(xCompositeRedirectSubwindows(composite, root))
        val check = connection.newId()
        connection.send(xCreateWindow(check, root))
        val checkId = byteArrayOf(check.toByte(), (check shr 8).toByte(), (check shr 16).toByte(), (check shr 24).toByte())
        connection.send(xChangeProperty(root, atoms.check, ATOM_WINDOW, 32, checkId))
        connection.send(xChangeProperty(check, atoms.check, ATOM_WINDOW, 32, checkId))
        val dpi = DPI_BASE * server.output.scale
        connection.send(xChangeProperty(root, atoms.resourceManager, ATOM_STRING, 8, "Xft.dpi: $dpi\n".toByteArray()))
    }

    private fun handle(event: XEvent) {
        when (event.type) {
            XEventType.CREATE_NOTIFY -> synchronized(server) { windows[event.u32(8)] = XWindow(event.u32(8), event.u8(22) != 0) }
            XEventType.MAP_REQUEST -> mapRequest(event.u32(8))
            XEventType.CONFIGURE_REQUEST -> configureRequest(event)
            XEventType.CLIENT_MESSAGE -> clientMessage(event)
            XEventType.PROPERTY_NOTIFY -> synchronized(server) { windows[event.u32(4)] }?.let { refresh(it) }
            XEventType.DESTROY_NOTIFY -> synchronized(server) { windows.remove(event.u32(8))?.let(::forget) }
        }
    }

    private fun mapRequest(id: Int) {
        val window = synchronized(server) { windows.getOrPut(id) { XWindow(id, false) } }
        connection.send(xChangeEventMask(id, XMask.PROPERTY_CHANGE))
        refresh(window)
        connection.send(xMapWindow(id))
        synchronized(server) {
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
        connection.send(xConfigureWindow(event.u32(8), granted, *values.toIntArray()))
    }

    private fun clientMessage(event: XEvent) {
        if (event.u32(8) != atoms.serial) return
        synchronized(server) {
            val window = windows.getOrPut(event.u32(4)) { XWindow(event.u32(4), false) }
            window.serial = (event.u32(12).toLong() and 0xffffffffL) or ((event.u32(16).toLong() and 0xffffffffL) shl 32)
            attach(window)
        }
    }

    private fun refresh(window: XWindow) {
        val title = connection.property(window.id, atoms.netName, PROPERTY_SIZE)?.text()
            ?: connection.property(window.id, ATOM_WM_NAME, PROPERTY_SIZE)?.text()
            ?: ""
        val wmClass = connection.property(window.id, atoms.wmClass, PROPERTY_SIZE)?.text()?.split('\u0000')?.filter { it.isNotEmpty() }?.lastOrNull().orEmpty()
        val protocols = connection.property(window.id, atoms.protocols, PROPERTY_SIZE)
        synchronized(server) {
            window.title = title
            window.wmClass = wmClass
            window.canDelete = protocols != null && (0 until protocols.count).any { protocols.u32(it) == atoms.deleteWindow }
            window.toplevel?.describe(title, wmClass)
        }
    }

    override fun surfaceSerial(
        surface: Surface,
        serial: Long,
    ) {
        surfaces[serial] = surface
        windows.values.firstOrNull { it.serial == serial }?.let(::attach)
    }

    private fun attach(window: XWindow) {
        if (window.toplevel != null || window.overrideRedirect || !window.mapRequested) return
        val surface = window.serial?.let { surfaces.remove(it) } ?: return
        val xdg = XdgSurface(surface.client, 0, 1, surface)
        val toplevel = XdgToplevel(surface.client, 0, 1, xdg)
        toplevel.external = window
        toplevel.describe(window.title, window.wmClass)
        xdg.toplevel = toplevel
        window.toplevel = toplevel
        if (surface.hasContent) xdg.onCommit()
    }

    private fun forget(window: XWindow) {
        window.toplevel?.let { toplevel ->
            server.windowManager.toplevelDestroyed(toplevel)
            toplevel.xdg.onDestroy()
        }
        window.toplevel = null
    }

    private companion object {
        const val ATOM_WM_NAME = 39
    }
}
