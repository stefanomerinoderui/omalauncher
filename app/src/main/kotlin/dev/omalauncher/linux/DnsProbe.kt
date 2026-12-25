package dev.omalauncher.linux

import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import kotlin.random.Random

private const val DNS_PORT = 53
private const val ANSWER_MS = 1000
private const val HEADER_BYTES = 12

internal fun answeringFirst(
    servers: List<InetAddress>,
    probes: ExecutorService,
    answers: (InetAddress) -> Boolean,
): List<InetAddress> {
    val results = probes.invokeAll(servers.map { Callable { answers(it) } })
    val (up, down) = servers.zip(results).partition { (_, result) -> runCatching { result.get() }.getOrDefault(false) }
    return (up + down).map { it.first }
}

internal fun answersDns(
    server: InetAddress,
    network: Network?,
    port: Int = DNS_PORT,
): Boolean =
    runCatching {
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            socket.soTimeout = ANSWER_MS
            val query = rootServersQuery(Random.nextInt(0x10000))
            socket.connect(InetSocketAddress(server, port))
            socket.send(DatagramPacket(query, query.size))
            val reply = DatagramPacket(ByteArray(512), 512)
            socket.receive(reply)
            reply.length >= HEADER_BYTES && reply.data[0] == query[0] && reply.data[1] == query[1]
        }
    }.getOrDefault(false)

private fun rootServersQuery(id: Int): ByteArray {
    val recursionDesired: Byte = 1
    val questions: Byte = 1
    val typeNs: Byte = 2
    val classInternet: Byte = 1
    val header = byteArrayOf((id shr 8).toByte(), id.toByte(), recursionDesired, 0, 0, questions, 0, 0, 0, 0, 0, 0)
    val rootName: Byte = 0
    return header + byteArrayOf(rootName, 0, typeNs, 0, classInternet)
}
