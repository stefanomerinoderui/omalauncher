package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class DnsProbeTest {
    private val here = InetAddress.getLoopbackAddress()

    private fun withServer(
        reply: (ByteArray) -> ByteArray?,
        check: (port: Int) -> Unit,
    ) = DatagramSocket(0, here).use { server ->
        thread(isDaemon = true) {
            runCatching {
                val query = DatagramPacket(ByteArray(512), 512)
                server.receive(query)
                reply(query.data.copyOf(query.length))?.let { server.send(DatagramPacket(it, it.size, query.socketAddress)) }
            }
        }
        check(server.localPort)
    }

    @Test
    fun anyReplyToTheQuestionIsAnAnswer() {
        withServer({ it }) { assertTrue(answersDns(here, null, it)) }
    }

    @Test
    fun silenceAndOtherRepliesAreNot() {
        withServer({ null }) { assertFalse(answersDns(here, null, it)) }
        withServer({ q -> q.also { it[0] = (it[0] + 1).toByte() } }) { assertFalse(answersDns(here, null, it)) }
    }

    @Test
    fun answeringServersMoveUpAndKeepTheirOrder() {
        val (old, router, second) = listOf("2001:db8::1", "192.0.2.1", "192.0.2.2").map(InetAddress::getByName)
        val probes = Executors.newCachedThreadPool()
        assertEquals(listOf(router, second, old), answeringFirst(listOf(old, router, second), probes) { it != old })
        assertEquals(listOf(old, router), answeringFirst(listOf(old, router), probes) { false })
        probes.shutdown()
    }
}
