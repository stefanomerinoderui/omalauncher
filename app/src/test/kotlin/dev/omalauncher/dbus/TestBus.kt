package dev.omalauncher.dbus

import org.junit.Assume.assumeTrue
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TestBus : ExternalResource() {
    private val dir = TemporaryFolder()
    private lateinit var daemon: Process
    private lateinit var socket: File
    private val opened = ArrayList<DBusConnection>()

    val address get() = "unix:path=${socket.path}"

    override fun before() {
        val program = System.getenv("PATH").split(':').map { File(it, "dbus-daemon") }.firstOrNull { it.canExecute() }
        assumeTrue("needs dbus-daemon", program != null)
        dir.create()
        socket = File(dir.root, "bus")
        daemon = ProcessBuilder(program!!.path, "--session", "--address=$address", "--nofork", "--nopidfile").redirectErrorStream(true).start()
        val end = System.nanoTime() + 10_000_000_000
        while (!socket.exists() && System.nanoTime() < end) Thread.sleep(10)
    }

    override fun after() {
        opened.forEach { it.close() }
        if (::daemon.isInitialized) daemon.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        dir.delete()
    }

    fun socket(): DBusSocket {
        val channel = SocketChannel.open(UnixDomainSocketAddress.of(socket.path))
        return object : DBusSocket {
            override val input: InputStream = Channels.newInputStream(channel)
            override val output = java.io.FilterOutputStream(Channels.newOutputStream(channel))

            override fun close() = channel.close()
        }
    }

    fun connect(onMessage: (DBusMessage) -> Unit = {}): DBusConnection {
        val connection = DBusConnection(socket(), onMessage)
        opened += connection
        connection.authenticate(ownUid())
        thread(isDaemon = true) { runCatching { connection.readUntilClosed() } }
        connection.callBus("Hello")
        return connection
    }

    companion object {
        fun ownUid(): Int = java.nio.file.Files.getAttribute(java.nio.file.Path.of("/proc/self"), "unix:uid") as Int
    }
}
