package dev.omalauncher.dbus

import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class DBusCallException(
    val error: String,
    message: String,
) : IOException(message)

interface DBusSocket : Closeable {
    val input: InputStream
    val output: OutputStream

    val passesFds: Boolean get() = false

    fun receivedFiles(): List<File> = emptyList()
}

class DBusConnection(
    private val socket: DBusSocket,
    private val onMessage: (DBusMessage) -> Unit,
) : Closeable {
    private val calls = ConcurrentHashMap<UInt, CompletableFuture<DBusMessage>>()
    private var lastSerial = 0u

    @WorkerThread
    fun authenticate(uid: Int) {
        socket.output.write(0)
        val identity = uid.toString().map { "%02x".format(it.code) }.joinToString("")
        answer("AUTH EXTERNAL $identity", expected = "OK")
        if (socket.passesFds) answer("NEGOTIATE_UNIX_FD", expected = "AGREE_UNIX_FD")
        line("BEGIN")
    }

    private fun answer(
        command: String,
        expected: String,
    ) {
        line(command)
        val answer = readLine()
        if (!answer.startsWith(expected)) throw IOException("the bus answered '$answer' to ${command.substringBefore(' ')}")
    }

    private fun line(text: String) {
        socket.output.write("$text\r\n".toByteArray())
        socket.output.flush()
    }

    private fun readLine(): String {
        val line = StringBuilder()
        while (!line.endsWith("\r\n")) {
            val byte = socket.input.read()
            if (byte < 0 || line.length > MAX_LINE) throw IOException("the bus refused the connection")
            line.append(byte.toChar())
        }
        return line.trim().toString()
    }

    @WorkerThread
    fun readUntilClosed() {
        try {
            while (true) dispatch(DBusMessage.read(socket.input).copy(files = socket.receivedFiles()))
        } finally {
            close()
        }
    }

    private fun dispatch(message: DBusMessage) {
        when (message.type) {
            DBusMessage.Type.RETURN, DBusMessage.Type.ERROR -> message.replyTo?.let(calls::remove)?.complete(message)
            else -> onMessage(message)
        }
    }

    @AnyThread
    fun send(message: DBusMessage) {
        synchronized(this) { write(message, nextSerial()) }
    }

    private fun nextSerial(): UInt = ++lastSerial

    private fun write(
        message: DBusMessage,
        serial: UInt,
    ) {
        socket.output.write(message.encode(serial))
        socket.output.flush()
    }

    @WorkerThread
    fun callBus(
        member: String,
        signature: String = "",
        vararg body: Any,
    ): List<Any> = call(DBusMessage(DBusMessage.Type.CALL, BUS_PATH, BUS, member, destination = BUS, signature = signature, body = body.toList()))

    @WorkerThread
    fun call(message: DBusMessage): List<Any> {
        val reply = CompletableFuture<DBusMessage>()
        val serial =
            synchronized(this) {
                nextSerial().also {
                    calls[it] = reply
                    write(message, it)
                }
            }
        val answer =
            try {
                reply.get(CALL_SECONDS, TimeUnit.SECONDS)
            } catch (e: ExecutionException) {
                throw IOException(e.cause?.message, e)
            } catch (e: TimeoutException) {
                throw IOException("no answer to ${message.member}", e)
            } finally {
                calls.remove(serial)
            }
        if (answer.type == DBusMessage.Type.ERROR) throw DBusCallException(answer.error.orEmpty(), answer.body.firstOrNull().toString())
        return answer.body
    }

    fun reply(
        to: DBusMessage,
        signature: String = "",
        vararg body: Any,
    ) {
        if (to.wantsReply) send(DBusMessage(DBusMessage.Type.RETURN, replyTo = to.serial, destination = to.sender, signature = signature, body = body.toList(), wantsReply = false))
    }

    fun refuse(
        to: DBusMessage,
        error: String,
        why: String,
    ) {
        if (to.wantsReply) send(DBusMessage(DBusMessage.Type.ERROR, error = error, replyTo = to.serial, destination = to.sender, signature = "s", body = listOf(why), wantsReply = false))
    }

    override fun close() {
        socket.close()
        calls.values.forEach { it.completeExceptionally(IOException("the bus closed the connection")) }
    }

    companion object {
        const val BUS = "org.freedesktop.DBus"
        const val BUS_PATH = "/org/freedesktop/DBus"
        private const val CALL_SECONDS = 25L
        private const val MAX_LINE = 1024
    }
}
