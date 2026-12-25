package dev.omalauncher.dbus

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DBusMessage(
    val type: Type,
    val path: String? = null,
    val iface: String? = null,
    val member: String? = null,
    val error: String? = null,
    val replyTo: UInt? = null,
    val destination: String? = null,
    val sender: String? = null,
    val signature: String = "",
    val body: List<Any> = emptyList(),
    val wantsReply: Boolean = true,
    val serial: UInt = 0u,
    val files: List<File> = emptyList(),
) {
    enum class Type { CALL, RETURN, ERROR, SIGNAL }

    internal fun encode(serial: UInt): ByteArray {
        val content = DBusWriter().apply { write(signature, body) }.bytes()
        val fields =
            listOfNotNull(
                path?.let { field(PATH, "o", it) },
                iface?.let { field(INTERFACE, "s", it) },
                member?.let { field(MEMBER, "s", it) },
                error?.let { field(ERROR_NAME, "s", it) },
                replyTo?.let { field(REPLY_SERIAL, "u", it) },
                destination?.let { field(DESTINATION, "s", it) },
                signature.ifEmpty { null }?.let { field(SIGNATURE, "g", it) },
            )
        val header = DBusWriter()
        header.write(
            HEADER,
            listOf(LITTLE_ENDIAN, (type.ordinal + 1).toByte(), if (wantsReply) 0.toByte() else NO_REPLY, VERSION, content.size.toUInt(), serial, fields),
        )
        header.align(HEADER_ALIGNMENT)
        return header.bytes() + content
    }

    private fun field(
        code: Byte,
        signature: String,
        value: Any,
    ) = listOf(code, Variant(signature, value))

    companion object {
        private const val HEADER = "yyyyuua(yv)"
        private const val HEADER_ALIGNMENT = 8
        private const val START_SIZE = 16
        private const val FIELDS_LENGTH_AT = 12
        private const val BODY_LENGTH_AT = 4
        private const val MAX_SIZE = 32 shl 20
        private const val LITTLE_ENDIAN = 'l'.code.toByte()
        private const val VERSION: Byte = 1
        private const val NO_REPLY: Byte = 1

        private const val PATH: Byte = 1
        private const val INTERFACE: Byte = 2
        private const val MEMBER: Byte = 3
        private const val ERROR_NAME: Byte = 4
        private const val REPLY_SERIAL: Byte = 5
        private const val DESTINATION: Byte = 6
        private const val SENDER: Byte = 7
        private const val SIGNATURE: Byte = 8

        internal fun read(input: InputStream): DBusMessage {
            val start = input.exactly(START_SIZE)
            val order = if (start[0] == LITTLE_ENDIAN) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            val lengths = ByteBuffer.wrap(start).order(order)
            val bodyLength = size(lengths.getInt(BODY_LENGTH_AT))
            val headerLength = START_SIZE + size(lengths.getInt(FIELDS_LENGTH_AT))
            val padded = (headerLength + HEADER_ALIGNMENT - 1) / HEADER_ALIGNMENT * HEADER_ALIGNMENT
            val header = DBusReader(start + input.exactly(padded - START_SIZE), order).read(HEADER)
            return decode(header, input.exactly(bodyLength), order)
        }

        private fun size(length: Int): Int = if (length in 0..MAX_SIZE) length else throw DBusFormatException("message part of $length bytes")

        private fun decode(
            header: List<Any>,
            body: ByteArray,
            order: ByteOrder,
        ): DBusMessage {
            val type = Type.entries.getOrNull((header[1] as Byte) - 1) ?: throw DBusFormatException("message type ${header[1]}")
            val fields = (header[6] as List<*>).associate { field -> (field as List<*>).let { it[0] as Byte to (it[1] as Variant).value } }
            val signature = fields[SIGNATURE] as? String ?: ""
            return DBusMessage(
                type,
                path = fields[PATH] as? String,
                iface = fields[INTERFACE] as? String,
                member = fields[MEMBER] as? String,
                error = fields[ERROR_NAME] as? String,
                replyTo = fields[REPLY_SERIAL] as? UInt,
                destination = fields[DESTINATION] as? String,
                sender = fields[SENDER] as? String,
                signature = signature,
                body = DBusReader(body, order).read(signature),
                wantsReply = type == Type.CALL && (header[2] as Byte).toInt() and NO_REPLY.toInt() == 0,
                serial = header[5] as UInt,
            )
        }

        private fun InputStream.exactly(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var at = 0
            while (at < count) {
                val read = read(bytes, at, count - at)
                if (read < 0) throw EOFException("the bus closed the connection")
                at += read
            }
            return bytes
        }
    }
}
