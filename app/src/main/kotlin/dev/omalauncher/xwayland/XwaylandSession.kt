package dev.omalauncher.xwayland

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import android.util.Log
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.run
import dev.omalauncher.wayland.WaylandServer
import java.io.File
import kotlin.concurrent.thread

private const val TAG = "xwayland"

private const val MAX_BACKOFF_MS = 60_000L

private const val MISSING = 3

class XwaylandSession(
    private val proot: Proot,
    private val server: WaylandServer,
) {
    private val socketFile = File(proot.runtimeDir, SOCKET)
    private val runLock = Object()
    private var running = false
    private var started = false

    fun start() {
        synchronized(runLock) {
            running = true
            runLock.notify()
        }
        if (started) return
        started = true
        thread(name = "xwayland", isDaemon = true) { supervise() }
    }

    fun stop() = synchronized(runLock) { running = false }

    private fun supervise() {
        var backoff = 1000L
        while (true) {
            synchronized(runLock) { while (!running) runLock.wait() }
            val startedAt = SystemClock.elapsedRealtime()
            val code = runCatching { runOnce() }.getOrElse { Log.w(TAG, "xwayland failed", it); -1 }
            if (code == MISSING) {
                started = false
                return
            }
            if (SystemClock.elapsedRealtime() - startedAt > MAX_BACKOFF_MS) backoff = 1000L
            Log.w(TAG, "xwayland exited $code; restarting in ${backoff / 1000} s")
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun runOnce(): Int {
        socketFile.delete()
        val listener = LocalSocket()
        listener.bind(LocalSocketAddress(socketFile.path, LocalSocketAddress.Namespace.FILESYSTEM))
        val accepting = LocalServerSocket(listener.fileDescriptor)
        thread(name = "xwayland-accept", isDaemon = true) {
            runCatching { accepting.accept() }.getOrNull()?.let { connection ->
                val xwm = Xwm(server, connection.inputStream, connection.outputStream)
                server.xwayland = xwm
                xwm.start()
            }
        }
        try {
            return proot.run(GUEST_SCRIPT) { Log.i(TAG, "[xwayland] $it") }
        } finally {
            accepting.close()
            listener.close()
            socketFile.delete()
        }
    }

    companion object {
        const val SOCKET = "xwm"
        const val DISPLAY = ":0"

        private val GUEST_SCRIPT =
            """
            command -v Xwayland >/dev/null && command -v python3 >/dev/null || exit $MISSING
            rm -f /tmp/.X0-lock /tmp/.X11-unix/X0
            exec python3 - <<'PY'
            import os, socket
            s = socket.socket(socket.AF_UNIX)
            s.connect("${Proot.GUEST_RUNTIME_DIR}/$SOCKET")
            os.set_inheritable(s.fileno(), True)
            os.environ.pop("LIBGL_DRIVERS_PATH", None)
            os.execvp("Xwayland", ["Xwayland", "$DISPLAY", "-rootless", "-noreset", "-nolisten", "tcp", "-extension", "MIT-SHM", "-wm", str(s.fileno())])
            PY
            """.trimIndent()
    }
}
