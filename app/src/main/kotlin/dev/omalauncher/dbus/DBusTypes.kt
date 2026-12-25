package dev.omalauncher.dbus

import java.io.IOException

class DBusFormatException(
    message: String,
) : IOException(message)

data class Variant(
    val signature: String,
    val value: Any,
)

@JvmInline
value class FdIndex(
    val index: Int,
)

internal const val MAX_DEPTH = 64

private const val NO_TYPE = ' '

internal fun splitSignature(signature: String): List<String> {
    val types = ArrayList<String>()
    var at = 0
    while (at < signature.length) {
        val end = endOfType(signature, at, 0)
        types += signature.substring(at, end)
        at = end
    }
    return types
}

private fun endOfType(
    signature: String,
    at: Int,
    depth: Int,
): Int {
    if (depth > MAX_DEPTH) throw DBusFormatException("signature nested too deeply")
    return when (val type = signature.getOrElse(at) { NO_TYPE }) {
        'a' -> endOfType(signature, at + 1, depth + 1)
        '(' -> endOfGroup(signature, at, ')', depth)
        '{' -> endOfGroup(signature, at, '}', depth)
        in "ybnqiuxtdsogvh" -> at + 1
        else -> throw DBusFormatException("bad type $type in signature '$signature'")
    }
}

private fun endOfGroup(
    signature: String,
    at: Int,
    close: Char,
    depth: Int,
): Int {
    var next = at + 1
    while (signature.getOrNull(next) != close) next = endOfType(signature, next, depth + 1)
    if (next == at + 1) throw DBusFormatException("empty group in signature '$signature'")
    return next + 1
}

internal fun alignmentOf(type: Char) =
    when (type) {
        'y', 'g', 'v' -> 1
        'n', 'q' -> 2
        'b', 'i', 'u', 's', 'o', 'a', 'h' -> 4
        'x', 't', 'd', '(', '{' -> 8
        else -> throw DBusFormatException("bad type $type")
    }
