package dev.omalauncher.linux.portal

import android.util.Log
import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import dev.omalauncher.dbus.DBusConnection
import dev.omalauncher.dbus.LocalDBusSocket
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

private const val TAG = "portal"

class SessionPortal(
    private val rootfs: File,
    private val host: PortalHost,
    private val scope: CoroutineScope,
) {
    @Volatile private var portal: DesktopPortal? = null

    @AnyThread
    fun connect(bus: File) {
        thread(name = "portal", isDaemon = true) {
            if (hasOwnPortal(rootfs)) return@thread Unit.also { Log.i(TAG, "Linux has a portal of its own") }
            try {
                serve(bus)
            } catch (e: IOException) {
                Log.w(TAG, "the portal ended: ${e.message}")
            }
        }
    }

    @AnyThread
    fun appearanceChanged() {
        val portal = portal ?: return
        thread(name = "portal-appearance", isDaemon = true) {
            runCatching(portal::appearanceChanged).onFailure { Log.w(TAG, "can't announce the theme", it) }
        }
    }

    @WorkerThread
    private fun serve(bus: File) {
        val serving = DesktopPortal(host, scope)
        val connection = DBusConnection(LocalDBusSocket(bus), serving::receive)
        connection.authenticate(GUEST_UID)
        thread(name = "portal-start", isDaemon = true) { start(serving, connection) }
        try {
            connection.readUntilClosed()
        } finally {
            portal = null
            serving.closed()
        }
    }

    @WorkerThread
    private fun start(
        serving: DesktopPortal,
        connection: DBusConnection,
    ) {
        try {
            connection.callBus("Hello")
            if (serving.serve(connection)) {
                portal = serving
                return Unit.also { Log.i(TAG, "serving ${DesktopPortal.NAME}") }
            }
            Log.i(TAG, "another program serves ${DesktopPortal.NAME}")
        } catch (e: IOException) {
            Log.w(TAG, "can't serve ${DesktopPortal.NAME}", e)
        }
        connection.close()
    }

    companion object {
        private const val GUEST_UID = 0
        private const val BACKENDS = "usr/share/xdg-desktop-portal/portals"

        @WorkerThread
        internal fun hasOwnPortal(rootfs: File) = File(rootfs, BACKENDS).list { _, name -> name.endsWith(".portal") }.orEmpty().isNotEmpty()
    }
}
