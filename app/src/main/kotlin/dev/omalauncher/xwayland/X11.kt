package dev.omalauncher.xwayland

import dev.omalauncher.wayland.Geometry
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object XOp {
    const val CREATE_WINDOW = 1
    const val CHANGE_WINDOW_ATTRIBUTES = 2
    const val GET_WINDOW_ATTRIBUTES = 3
    const val MAP_WINDOW = 8
    const val CONFIGURE_WINDOW = 12
    const val GET_GEOMETRY = 14
    const val QUERY_TREE = 15
    const val INTERN_ATOM = 16
    const val CHANGE_PROPERTY = 18
    const val GET_PROPERTY = 20
    const val SEND_EVENT = 25
    const val OPEN_FONT = 45
    const val CREATE_GLYPH_CURSOR = 94
    const val QUERY_EXTENSION = 98
    const val KILL_CLIENT = 113
}

internal object XEventType {
    const val CREATE_NOTIFY = 16
    const val DESTROY_NOTIFY = 17
    const val UNMAP_NOTIFY = 18
    const val MAP_NOTIFY = 19
    const val MAP_REQUEST = 20
    const val CONFIGURE_NOTIFY = 22
    const val CONFIGURE_REQUEST = 23
    const val PROPERTY_NOTIFY = 28
    const val CLIENT_MESSAGE = 33
}

internal object XMask {
    const val STRUCTURE_NOTIFY = 0x20000
    const val SUBSTRUCTURE_NOTIFY = 0x80000
    const val SUBSTRUCTURE_REDIRECT = 0x100000
    const val FOCUS_CHANGE = 0x200000
    const val PROPERTY_CHANGE = 0x400000
}

internal object XConfigure {
    const val X = 0x1
    const val Y = 0x2
    const val WIDTH = 0x4
    const val HEIGHT = 0x8
    const val BORDER_WIDTH = 0x10
}

internal class XEvent(
    val bytes: ByteArray,
) {
    private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    val type get() = bytes[0].toInt() and 0x7f

    fun u8(at: Int) = bytes[at].toInt() and 0xff

    fun u16(at: Int) = buf.getShort(at).toInt() and 0xffff

    fun i16(at: Int) = buf.getShort(at).toInt()

    fun u32(at: Int) = buf.getInt(at)
}

internal class XReply(
    val bytes: ByteArray,
) {
    private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    val data get() = bytes[1].toInt() and 0xff

    fun u8(at: Int) = bytes[at].toInt() and 0xff

    fun u16(at: Int) = buf.getShort(at).toInt() and 0xffff

    fun i16(at: Int) = buf.getShort(at).toInt()

    fun u32(at: Int) = buf.getInt(at)

    val extra get() = bytes.copyOfRange(32, bytes.size)
}

internal class XProperty(
    val type: Int,
    val format: Int,
    val value: ByteArray,
) {
    fun text() = String(value, Charsets.UTF_8)

    fun u32(index: Int) = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN).getInt(index * 4)

    val count get() = if (format == 0) 0 else value.size * 8 / format
}

internal fun pad4(n: Int) = (n + 3) and 3.inv()

internal fun xRequest(
    opcode: Int,
    data: Int,
    body: ByteArray,
): ByteArray {
    val body4 = body.copyOf(pad4(body.size))
    val out = ByteBuffer.allocate(4 + body4.size).order(ByteOrder.LITTLE_ENDIAN)
    out.put(opcode.toByte()).put(data.toByte()).putShort(((4 + body4.size) / 4).toShort()).put(body4)
    return out.array()
}

internal fun xBody(vararg words: Int): ByteArray {
    val out = ByteBuffer.allocate(words.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (w in words) out.putInt(w)
    return out.array()
}

internal fun xInternAtom(name: String): ByteArray {
    val text = name.toByteArray(Charsets.US_ASCII)
    val body = ByteBuffer.allocate(4 + text.size).order(ByteOrder.LITTLE_ENDIAN)
    body.putShort(text.size.toShort()).putShort(0).put(text)
    return xRequest(XOp.INTERN_ATOM, 0, body.array())
}

internal fun xGetProperty(
    window: Int,
    property: Int,
    maxUnits: Int = 1024,
) = xRequest(XOp.GET_PROPERTY, 0, xBody(window, property, 0, 0, maxUnits))

internal fun xChangeProperty(
    window: Int,
    property: Int,
    type: Int,
    format: Int,
    data: ByteArray,
): ByteArray {
    val body = ByteBuffer.allocate(20 + data.size).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(window).putInt(property).putInt(type).put(format.toByte()).put(0).putShort(0).putInt(data.size * 8 / format).put(data)
    return xRequest(XOp.CHANGE_PROPERTY, 0, body.array())
}

internal fun xChangeEventMask(
    window: Int,
    mask: Int,
) = xRequest(XOp.CHANGE_WINDOW_ATTRIBUTES, 0, xBody(window, 0x800, mask))

internal fun xSetCursor(
    window: Int,
    cursor: Int,
) = xRequest(XOp.CHANGE_WINDOW_ATTRIBUTES, 0, xBody(window, 0x4000, cursor))

internal fun xOpenFont(
    id: Int,
    name: String,
): ByteArray {
    val text = name.toByteArray(Charsets.US_ASCII)
    val body = ByteBuffer.allocate(8 + text.size).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(id).putShort(text.size.toShort()).putShort(0).put(text)
    return xRequest(XOp.OPEN_FONT, 0, body.array())
}

internal fun xCreateGlyphCursor(
    id: Int,
    font: Int,
    glyph: Int,
): ByteArray {
    val body = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(id).putInt(font).putInt(font).putShort(glyph.toShort()).putShort((glyph + 1).toShort())
    repeat(3) { body.putShort(0) }
    repeat(3) { body.putShort(-1) }
    return xRequest(XOp.CREATE_GLYPH_CURSOR, 0, body.array())
}

internal fun xGetGeometry(window: Int) = xRequest(XOp.GET_GEOMETRY, 0, xBody(window))

internal fun xQueryTree(window: Int) = xRequest(XOp.QUERY_TREE, 0, xBody(window))

internal fun xMapWindow(window: Int) = xRequest(XOp.MAP_WINDOW, 0, xBody(window))

internal fun xConfigureWindow(
    window: Int,
    mask: Int,
    vararg values: Int,
): ByteArray {
    val body = ByteBuffer.allocate(8 + values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(window).putShort(mask.toShort()).putShort(0)
    for (v in values) body.putInt(v)
    return xRequest(XOp.CONFIGURE_WINDOW, 0, body.array())
}

internal fun xQueryExtension(name: String): ByteArray {
    val text = name.toByteArray(Charsets.US_ASCII)
    val body = ByteBuffer.allocate(4 + text.size).order(ByteOrder.LITTLE_ENDIAN)
    body.putShort(text.size.toShort()).putShort(0).put(text)
    return xRequest(XOp.QUERY_EXTENSION, 0, body.array())
}

internal fun xCompositeQueryVersion(
    opcode: Int,
    major: Int,
    minor: Int,
) = xRequest(opcode, 0, xBody(major, minor))

internal fun xCompositeRedirectSubwindows(
    opcode: Int,
    window: Int,
) = xRequest(opcode, 2, xBody(window, 1))

internal fun xKillClient(resource: Int) = xRequest(XOp.KILL_CLIENT, 0, xBody(resource))

internal fun xCreateWindow(
    id: Int,
    parent: Int,
): ByteArray {
    val body = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(id).putInt(parent).putShort(0).putShort(0).putShort(1).putShort(1).putShort(0).putShort(1).putInt(0).putInt(0)
    return xRequest(XOp.CREATE_WINDOW, 0, body.array())
}

internal fun xClientMessage(
    window: Int,
    type: Int,
    vararg data: Int,
): ByteArray {
    val event = ByteBuffer.allocate(EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    event.put(XEventType.CLIENT_MESSAGE.toByte()).put(32).putShort(0).putInt(window).putInt(type)
    for (i in 0 until 5) event.putInt(data.getOrElse(i) { 0 })
    return xSendEvent(window, 0, event.array())
}

internal fun xConfigureNotify(
    window: Int,
    rect: Geometry,
    borderWidth: Int,
): ByteArray {
    val event = ByteBuffer.allocate(EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    event.put(XEventType.CONFIGURE_NOTIFY.toByte()).put(0).putShort(0).putInt(window).putInt(window).putInt(0)
    for (value in intArrayOf(rect.x, rect.y, rect.width, rect.height, borderWidth)) event.putShort(value.toShort())
    return xSendEvent(window, XMask.STRUCTURE_NOTIFY, event.array())
}

private fun xSendEvent(
    window: Int,
    mask: Int,
    event: ByteArray,
): ByteArray {
    val body = ByteBuffer.allocate(8 + EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    body.putInt(window).putInt(mask).put(event)
    return xRequest(XOp.SEND_EVENT, 0, body.array())
}

private const val EVENT_SIZE = 32

internal class XSetup(
    val root: Int,
    val width: Int,
    val height: Int,
    val idBase: Int,
    val idMask: Int,
) {
    fun owner(id: Int) = id and idMask.inv()
}

internal fun parseSetup(body: ByteArray): XSetup {
    val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
    val idBase = buf.getInt(4)
    val idMask = buf.getInt(8)
    val vendor = buf.getShort(16).toInt() and 0xffff
    val formats = body[21].toInt() and 0xff
    val screen = 32 + pad4(vendor) + formats * 8
    return XSetup(buf.getInt(screen), buf.getShort(screen + 20).toInt() and 0xffff, buf.getShort(screen + 22).toInt() and 0xffff, idBase, idMask)
}

internal fun geometryOf(reply: XReply) = Geometry(reply.i16(12), reply.i16(14), reply.u16(16), reply.u16(18))

internal class X11Connection(
    private val input: InputStream,
    private val output: OutputStream,
) {
    lateinit var setup: XSetup
        private set

    private var sequence = 0
    private val writeLock = Any()
    private val queued = ArrayDeque<XEvent>()
    private var nextId = 1

    fun connect(): Boolean {
        synchronized(writeLock) {
            output.write(byteArrayOf('l'.code.toByte(), 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0))
            output.flush()
        }
        val head = readFully(8)
        val length = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getShort(6).toInt() and 0xffff
        val body = readFully(length * 4)
        if (head[0].toInt() != 1) return false
        setup = parseSetup(body)
        return true
    }

    fun newId(): Int {
        val mask = setup.idMask
        return setup.idBase or ((nextId++ shl Integer.numberOfTrailingZeros(mask)) and mask)
    }

    fun send(request: ByteArray): Int =
        synchronized(writeLock) {
            output.write(request)
            output.flush()
            ++sequence
        }

    fun request(request: ByteArray): XReply? {
        val wanted = send(request) and 0xffff
        while (true) {
            val first = readFully(32)
            when (first[0].toInt()) {
                0 -> if ((ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).getShort(2).toInt() and 0xffff) == wanted) return null
                1 -> {
                    val extra = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                    val all = if (extra > 0) first + readFully(extra * 4) else first
                    if ((ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).getShort(2).toInt() and 0xffff) == wanted) return XReply(all)
                }
                else -> queued.addLast(XEvent(first))
            }
        }
    }

    fun nextEvent(): XEvent {
        queued.removeFirstOrNull()?.let { return it }
        while (true) {
            val first = readFully(32)
            when (first[0].toInt()) {
                0 -> Unit
                1 -> {
                    val extra = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                    if (extra > 0) readFully(extra * 4)
                }
                else -> return XEvent(first)
            }
        }
    }

    fun extension(name: String): Int? {
        val reply = request(xQueryExtension(name)) ?: return null
        return if (reply.u8(8) != 0) reply.u8(9) else null
    }

    fun atom(name: String): Int = request(xInternAtom(name))?.u32(8) ?: 0

    fun property(
        window: Int,
        property: Int,
        maxUnits: Int = 1024,
    ): XProperty? {
        val reply = request(xGetProperty(window, property, maxUnits)) ?: return null
        val format = reply.u8(1)
        if (format == 0) return null
        val units = reply.u32(16)
        return XProperty(reply.u32(8), format, reply.extra.copyOf(units * format / 8))
    }

    fun parent(window: Int): Int? = request(xQueryTree(window))?.u32(12)

    fun geometry(window: Int): Geometry? = request(xGetGeometry(window))?.let(::geometryOf)

    private fun readFully(count: Int): ByteArray {
        val out = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(out, read, count - read)
            if (n < 0) throw EOFException()
            read += n
        }
        return out
    }
}
