package dev.omalauncher.dbus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DBusTest {
    @get:Rule val bus = TestBus()

    private fun call(
        path: String,
        member: String,
        to: String?,
        signature: String = "",
        vararg body: Any,
    ) = DBusMessage(DBusMessage.Type.CALL, path, "test.Iface", member, destination = to, signature = signature, body = body.toList())

    @Test
    fun valuesSurviveTheWire() {
        val signature = "ybnqiuxtdsogva{sv}a(si)aaiayax(sb)"
        val values =
            listOf(
                7.toByte(), true, (-3).toShort(), 65535.toUShort(), -5, 4000000000u, -9L, ULong.MAX_VALUE, 1.5, "añb", "/a/b", "a{sv}",
                Variant("(iv)", listOf(1, Variant("s", "in"))),
                mapOf("a" to Variant("u", 1u), "b" to Variant("as", listOf("x", "yy"))),
                listOf(listOf("one", 1), listOf("two", 2)),
                listOf(listOf(1, 2), emptyList<Any>()),
                byteArrayOf(1, 2, 3),
                emptyList<Any>(),
                listOf("last", false),
            )
        val bytes = DBusWriter().apply { write(signature, values) }.bytes()
        val read = DBusReader(bytes, ByteOrder.LITTLE_ENDIAN).read(signature)
        val binary = values.indexOfFirst { it is ByteArray }
        assertArrayEquals(values[binary] as ByteArray, read[binary] as ByteArray)
        assertEquals(values.filterIndexed { i, _ -> i != binary }, read.filterIndexed { i, _ -> i != binary })
    }

    @Test
    fun brokenMessagesAreRefused() {
        val good = call("/a", "M", "x.y", "as", listOf("one", "two")).encode(1u)
        assertEquals(listOf(listOf("one", "two")), DBusMessage.read(ByteArrayInputStream(good)).body)
        for (at in good.indices) {
            for (value in listOf(0, 0x7f, 0xff)) {
                val bad = good.copyOf().also { it[at] = value.toByte() }
                runCatching { DBusMessage.read(ByteArrayInputStream(bad)) }.exceptionOrNull()?.let { assertTrue("$at=$value: $it", it is java.io.IOException) }
            }
        }
        for (signature in listOf("a", "(", "()", "z", "a{", "a".repeat(100) + "i")) assertThrows(signature, DBusFormatException::class.java) { splitSignature(signature) }
    }

    @Test
    fun programsCallEachOtherOverTheBus() {
        lateinit var server: DBusConnection
        server =
            bus.connect { m ->
                if (m.type != DBusMessage.Type.CALL) return@connect
                if (m.member == "Add") server.reply(m, "i", m.body.sumOf { it as Int }) else server.refuse(m, "test.No", "no ${m.member}")
            }
        assertEquals(listOf(1u), server.callBus("RequestName", "su", "test.Server", 4u))
        val signals = LinkedBlockingQueue<DBusMessage>()
        val client = bus.connect { if (it.member == "Changed") signals += it }
        client.callBus("AddMatch", "s", "type='signal',interface='test.Iface'")

        assertEquals(listOf(5), client.call(call("/a", "Add", "test.Server", "ii", 2, 3)))
        val refused = assertThrows(DBusCallException::class.java) { client.call(call("/a", "Other", "test.Server")) }
        assertEquals("test.No", refused.error)
        server.send(DBusMessage(DBusMessage.Type.SIGNAL, "/a", "test.Iface", "Changed", signature = "s", body = listOf("now")))
        assertEquals(listOf("now"), signals.poll(5, TimeUnit.SECONDS)?.body)
    }
}
