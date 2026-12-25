package dev.omalauncher.dbus

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class DBusReader(
    bytes: ByteArray,
    order: ByteOrder,
) {
    private val buffer = ByteBuffer.wrap(bytes).order(order)

    fun read(signature: String): List<Any> =
        try {
            splitSignature(signature).map { readValue(it, 0) }
        } catch (e: BufferUnderflowException) {
            throw DBusFormatException("message shorter than its signature '$signature'")
        }

    private fun align(to: Int) = moveTo(buffer.position() + (to - buffer.position() % to) % to)

    private fun moveTo(position: Int) {
        if (position < buffer.position() || position > buffer.limit()) throw DBusFormatException("length past the message's end")
        buffer.position(position)
    }

    private fun readValue(
        type: String,
        depth: Int,
    ): Any {
        if (depth > MAX_DEPTH) throw DBusFormatException("value nested too deeply")
        align(alignmentOf(type[0]))
        return when (type[0]) {
            'y' -> buffer.get()
            'b' -> buffer.getInt() != 0
            'n' -> buffer.getShort()
            'q' -> buffer.getShort().toUShort()
            'i' -> buffer.getInt()
            'u' -> buffer.getInt().toUInt()
            'h' -> FdIndex(buffer.getInt())
            'x' -> buffer.getLong()
            't' -> buffer.getLong().toULong()
            'd' -> buffer.getDouble()
            's', 'o' -> text(buffer.getInt())
            'g' -> text(buffer.get().toInt() and 0xff)
            'v' -> variant(depth)
            'a' -> array(type.substring(1), depth)
            else -> splitSignature(type.substring(1, type.length - 1)).map { readValue(it, depth + 1) }
        }
    }

    private fun bytes(length: Int): ByteArray {
        if (length < 0 || length > buffer.remaining()) throw DBusFormatException("length past the message's end")
        return ByteArray(length).also { buffer.get(it) }
    }

    private fun text(length: Int) = String(bytes(length)).also { buffer.get() }

    private fun variant(depth: Int): Variant {
        val signature = text(buffer.get().toInt() and 0xff)
        if (splitSignature(signature).size != 1) throw DBusFormatException("variant of '$signature'")
        return Variant(signature, readValue(signature, depth + 1))
    }

    private fun array(
        element: String,
        depth: Int,
    ): Any {
        val length = buffer.getInt()
        align(alignmentOf(element[0]))
        if (element == "y") return bytes(length)
        if (length < 0 || length > buffer.remaining()) throw DBusFormatException("length past the message's end")
        val end = buffer.position() + length
        val items = ArrayList<Any>()
        while (buffer.position() < end) items += readValue(element, depth + 1)
        if (element[0] != '{') return items
        return items.associate { entry -> (entry as List<Any>).let { it[0] to it[1] } }
    }
}
