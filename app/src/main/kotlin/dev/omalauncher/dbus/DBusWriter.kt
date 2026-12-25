package dev.omalauncher.dbus

internal class DBusWriter {
    private var buffer = ByteArray(256)
    private var size = 0

    fun bytes(): ByteArray = buffer.copyOf(size)

    fun align(to: Int) = repeat((to - size % to) % to) { byte(0) }

    fun write(
        signature: String,
        values: List<Any>,
    ) {
        val types = splitSignature(signature)
        require(types.size == values.size) { "${values.size} values for signature '$signature'" }
        types.forEachIndexed { i, type -> writeValue(type, values[i]) }
    }

    private fun writeValue(
        type: String,
        value: Any,
    ) {
        align(alignmentOf(type[0]))
        when (type[0]) {
            'y' -> byte((value as Byte).toInt())
            'b' -> number(if (value as Boolean) 1 else 0, bytes = 4)
            'n' -> number((value as Short).toLong(), bytes = 2)
            'q' -> number((value as UShort).toLong(), bytes = 2)
            'i' -> number((value as Int).toLong(), bytes = 4)
            'u' -> number((value as UInt).toLong(), bytes = 4)
            'h' -> number((value as FdIndex).index.toLong(), bytes = 4)
            'x' -> number(value as Long, bytes = 8)
            't' -> number((value as ULong).toLong(), bytes = 8)
            'd' -> number((value as Double).toRawBits(), bytes = 8)
            's', 'o' -> string(value as String)
            'g' -> signature(value as String)
            'v' -> variant(value as Variant)
            'a' -> array(type.substring(1), value)
            else -> write(type.substring(1, type.length - 1), value as List<Any>)
        }
    }

    private fun byte(value: Int) {
        if (size == buffer.size) buffer = buffer.copyOf(size * 2)
        buffer[size++] = value.toByte()
    }

    private fun raw(bytes: ByteArray) = bytes.forEach { byte(it.toInt()) }

    private fun number(
        value: Long,
        bytes: Int,
    ) = repeat(bytes) { byte((value shr (8 * it)).toInt()) }

    private fun string(value: String) {
        val bytes = value.toByteArray()
        number(bytes.size.toLong(), bytes = 4)
        raw(bytes)
        byte(0)
    }

    private fun signature(value: String) {
        val bytes = value.toByteArray()
        byte(bytes.size)
        raw(bytes)
        byte(0)
    }

    private fun variant(value: Variant) {
        signature(value.signature)
        writeValue(value.signature, value.value)
    }

    private fun array(
        element: String,
        value: Any,
    ) {
        val lengthAt = size
        number(0, bytes = 4)
        align(alignmentOf(element[0]))
        val start = size
        when (value) {
            is ByteArray -> raw(value)
            is Map<*, *> -> value.forEach { (k, v) -> writeValue(element, listOf(k!!, v!!)) }
            else -> (value as List<Any>).forEach { writeValue(element, it) }
        }
        val length = size - start
        repeat(4) { buffer[lengthAt + it] = (length shr (8 * it)).toByte() }
    }
}
