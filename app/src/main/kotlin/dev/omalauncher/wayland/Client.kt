package dev.omalauncher.wayland

import android.os.Process
import android.util.Log
import androidx.annotation.WorkerThread
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val TAG = "wl.client"

/** libwayland's limit for one message. */
private const val MAX_MESSAGE = 4096

abstract class Resource(
    val client: Client,
    val id: Int,
    val version: Int,
) {
    abstract val iface: String

    abstract fun request(
        opcode: Int,
        args: Args,
    )

    open fun onDestroy() {}

    fun event(opcode: Int) = Event(id, opcode)

    private var idFreed = false

    fun send(event: Event) = if (idFreed) event.releaseFd() else client.send(event)

    fun destroy() {
        if (client.unregister(id) != null) {
            client.zombie(this)
            onDestroy()
            idFreed = true
            // Ids we allocated aren't acknowledged: the client frees them itself.
            if (!isServerId(id)) client.send(Event(1, 1).uint(id)) // wl_display.delete_id
        }
    }
}

private const val SERVER_ID_START = 0xff000000.toInt()

fun isServerId(id: Int) = Integer.compareUnsigned(id, SERVER_ID_START) >= 0

fun interface Deferred {
    fun run()
}

class Client(
    val server: WaylandServer,
    private val fd: Int,
    private val sink: ((Event) -> Unit)? = null,
) {
    val objects = HashMap<Int, Resource>()

    @Volatile
    var pixelUnits = false
        private set

    @Volatile
    var aspectModes = false
        private set

    fun offerAspectModes() {
        if (aspectModes) return
        aspectModes = true
        all(OutputResource::class.java).forEach { it.sendState() }
    }

    @Volatile
    internal var scalesFractionally = false
        private set

    internal fun scaleFractionally() {
        scalesFractionally = true
        changeUnits(pixels = false)
    }

    fun usePixelUnits() {
        if (!scalesFractionally) changeUnits(pixels = true)
    }

    private fun changeUnits(pixels: Boolean) {
        if (pixelUnits == pixels) return
        pixelUnits = pixels
        all(OutputResource::class.java).forEach { it.sendState() }
        server.windowManager.clientUnitsChanged(this)
    }

    private var room: Size? = null

    val output: OutputInfo get() = room?.let(server.output::holding) ?: server.output

    fun makeRoom(needed: Size?) {
        val before = output
        room = needed
        if (output != before) all(OutputResource::class.java).forEach { it.sendState() }
    }

    var cursorRole: CursorRole? = null
        private set

    var cursor: CursorShape = CursorShape.System
        private set

    fun showCursor(shape: CursorShape) {
        cursor = shape
        server.input.cursorChanged(this)
    }

    fun setCursor(
        surface: Surface?,
        hotspotX: Int,
        hotspotY: Int,
    ) {
        val role = surface?.let { it.role ?: CursorRole(it).also { new -> it.role = new } } as? CursorRole
        cursorRole = role
        role?.use(hotspotX, hotspotY) ?: showCursor(CursorShape.Hidden)
    }

    fun setCursorShape(shape: CursorShape.Named) {
        cursorRole = null
        showCursor(shape)
    }

    private val fds = ArrayDeque<Int>()

    /**
     * Interfaces of destroyed ids until they're reused. Requests already in
     * flight to them are dropped, but any fds they carry must still be taken
     * off the queue, or later requests would get the wrong ones.
     */
    private val zombies = HashMap<Int, String>()

    fun zombie(resource: Resource) {
        if (resource.iface in FD_REQUESTS) zombies[resource.id] = resource.iface
    }

    private fun newBatch() =
        DeferredBatch<Surface>(
            onFailure = { Log.w(TAG, "deferred work", it) },
            publish = { server.contentChanged(it) },
        )

    private val readBatch = newBatch()
    private val pacedBatch = newBatch()

    internal var batch = readBatch
        private set

    @WorkerThread
    internal fun <T> applyPaced(work: () -> T): T {
        val result =
            synchronized(server) {
                batch = pacedBatch
                try {
                    work()
                } finally {
                    batch = readBatch
                }
            }
        pacedBatch.run()
        return result
    }

    /** Clients stall often under proot. */
    private val outbox = LinkedBlockingQueue<Event>()

    private val open = AtomicBoolean(true)
    val alive get() = open.get()

    init {
        objects[1] = DisplayResource(this)
    }

    private var nextServerId = SERVER_ID_START

    fun newServerId() = nextServerId++

    val pid by lazy { Native.peerPid(fd) }

    inline fun <reified T : Resource> get(id: Int): T? = objects[id] as? T

    fun <T : Resource> register(resource: T): T {
        zombies.remove(resource.id)
        objects.put(resource.id, resource)?.let { typed[it.javaClass]?.remove(it) }
        typed.getOrPut(resource.javaClass) { ArrayList() } += resource
        return resource
    }

    fun unregister(id: Int): Resource? = objects.remove(id)?.also { typed[it.javaClass]?.remove(it) }

    private val typed = HashMap<Class<*>, ArrayList<Resource>>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Resource> all(type: Class<T>): List<T> = (typed[type] ?: emptyList<Resource>()) as List<T>

    fun send(event: Event) {
        if (!alive) return event.releaseFd()
        if (sink != null) sink(event) else outbox.put(event)
    }

    fun postError(
        objectId: Int,
        code: Int,
        message: String,
    ) {
        Log.w(TAG, "protocol error on $objectId: $message")
        send(Event(1, 0).obj(objectId).uint(code).string(message))
        disconnect()
    }

    fun disconnect() {
        if (!open.compareAndSet(true, false)) return
        outbox.put(CLOSE)
    }

    private fun writeLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        val buf = ByteBuffer.allocateDirect(MAX_MESSAGE * 8).order(ByteOrder.LITTLE_ENDIAN)
        val sendFds = IntArray(MAX_FDS)
        val batch = ArrayList<Event>()
        try {
            while (true) {
                batch += outbox.take()
                outbox.drainTo(batch)
                var nfds = 0
                for (event in batch) {
                    if (event === CLOSE) {
                        flush(buf, sendFds, nfds)
                        return
                    }
                    if (buf.position() + event.size > buf.capacity() || (event.fd >= 0 && nfds == MAX_FDS)) {
                        if (!flush(buf, sendFds, nfds)) return
                        nfds = 0
                    }
                    buf.put(event.bytes, 0, event.size)
                    if (event.fd >= 0) sendFds[nfds++] = event.fd
                    if (event.closeFd) sent += event
                }
                batch.clear()
                if (!flush(buf, sendFds, nfds)) return
            }
        } catch (_: InterruptedException) {
        } finally {
            open.set(false)
            Native.shutdown(fd)
            outbox.drainTo(batch)
            (sent + batch).forEach(Event::releaseFd)
        }
    }

    private val sent = ArrayList<Event>()

    // Declared after every field writeLoop uses: those declared below it would still be null when it starts.
    private val writer = if (sink == null) thread(name = "wl-writer-$fd", isDaemon = true) { writeLoop() } else null

    private fun flush(
        buf: ByteBuffer,
        sendFds: IntArray,
        nfds: Int,
    ): Boolean {
        val len = buf.position()
        buf.clear()
        if (len == 0) return true
        val ok = Native.send(fd, buf, len, sendFds, nfds) >= 0
        sent.forEach(Event::releaseFd)
        sent.clear()
        if (ok) return true
        disconnect()
        return false
    }

    fun run() {
        val buf = ByteBuffer.allocateDirect(MAX_MESSAGE * 16).order(ByteOrder.LITTLE_ENDIAN)
        val fdTmp = IntArray(MAX_FDS + 1)
        val args = Args(buf, fds)
        var len = 0
        try {
            while (alive) {
                val n = Native.recv(fd, buf, len, fdTmp)
                if (n <= 0) break
                for (i in 1..fdTmp[0]) fds.addLast(fdTmp[i])
                len += n
                var pos = 0
                while (alive && len - pos >= 8) {
                    synchronized(server) {
                        while (alive && len - pos >= 8) {
                            val objectId = buf.getInt(pos)
                            val word = buf.getInt(pos + 4)
                            val size = word ushr 16
                            if (size < 8 || size > MAX_MESSAGE) {
                                postError(1, 1, "bad message size")
                                break
                            }
                            if (len - pos < size) break
                            args.reset(pos + 8, pos + size)
                            dispatch(objectId, word and 0xffff, args)
                            pos += size
                            if (!readBatch.isEmpty) break
                        }
                    }
                    if (readBatch.isEmpty) break
                    readBatch.run()
                }
                if (len - pos > 0) {
                    buf.limit(len).position(pos)
                    buf.compact()
                    buf.clear()
                }
                len -= pos
            }
        } finally {
            disconnect()
            writer?.join(1000)
            Native.shutdown(fd)
            synchronized(server) {
                objects.values.toList().forEach {
                    runCatching { it.onDestroy() }.onFailure { e -> Log.w(TAG, "cleanup", e) }
                }
                objects.clear()
                typed.clear()
                server.clients.remove(this)
            }
            fds.forEach(Native::close)
            Native.close(fd)
            Log.i(TAG, "client disconnected")
        }
    }

    private fun dispatch(
        objectId: Int,
        opcode: Int,
        args: Args,
    ) {
        val obj = objects[objectId]
        if (obj == null) {
            val iface = zombies[objectId]
            if (iface != null && FD_REQUESTS[iface]?.contains(opcode) == true) args.fd().takeIf { it >= 0 }?.let(Native::close)
            return
        }
        try {
            obj.request(opcode, args)
        } catch (e: Exception) {
            Log.w(TAG, "error handling ${obj.iface}#$opcode", e)
        }
    }

    private companion object {
        const val MAX_FDS = 28

        val FD_REQUESTS = mapOf("wl_shm" to setOf(0), "wl_data_offer" to setOf(1))
    }
}

private val CLOSE = Event(0, 0)

class DisplayResource(
    client: Client,
) : Resource(client, 1, 1) {
    override val iface = "wl_display"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> { // sync
                val cb = args.newId()
                client.send(Event(cb, 0).uint(client.server.nextSerial()))
                client.send(event(1).uint(cb))
            }
            1 -> client.register(RegistryResource(client, args.newId())).announce()
        }
    }
}

class RegistryResource(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "wl_registry"

    fun announce() {
        client.server.globals.forEachIndexed { i, g ->
            if (g.offered(client)) send(event(0).uint(i + 1).string(g.iface).uint(g.version))
        }
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode != 0) return
        val name = args.uint()
        val iface = args.string()
        val version = args.uint()
        val newId = args.newId()
        val global = client.server.globals.getOrNull(name - 1)
        if (global == null || global.iface != iface || !global.offered(client)) {
            client.postError(id, 0, "invalid global $name ($iface)")
            return
        }
        client.register(global.bind(client, newId, minOf(version, global.version)))
    }
}

class Global(
    val iface: String,
    val version: Int,
    val bind: (Client, Int, Int) -> Resource,
    val offered: (Client) -> Boolean = { true },
)
