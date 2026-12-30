package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBridgeTest {
    @Test
    fun configNamesTheSocketAndPipeWhereTheDaemonSeesThem() {
        for (dir in listOf("/run/user/0", "/data/user/0/dev.omalauncher/files/xdg")) {
            val config = pulseConfig(dir)
            assertTrue(config, "socket=$dir/pulse/native" in config)
            assertTrue(config, "file=$dir/audio.fifo" in config)
        }
    }

    @Test
    fun everyModuleIsLinkedIntoTheLaunchersOwnDaemon() {
        val linked = java.io.File("../scripts/fetch-pulse.sh").readText().substringAfter("MODULES=\"").substringBefore('"').split(Regex("\\s+"))
        val loaded = Regex("load-module module-(\\S+)").findAll(pulseConfig("/x")).map { it.groupValues[1] }.toList()
        assertEquals(emptyList<String>(), loaded - linked.toSet())
    }

    @Test
    fun onlyAQuickExitOfItsOwnIsAFailedStart() {
        assertTrue(failedToStart(code = 1, ranMs = 300))
        assertTrue(failedToStart(code = -1, ranMs = 3))
        assertFalse(failedToStart(code = 137, ranMs = 300))
        assertFalse(failedToStart(code = 1, ranMs = 60_000))
    }

    @Test
    fun partialPcmFramesCarryAcrossReads() {
        val stream = ByteArray(12) { it.toByte() }
        val buf = ByteArray(8)
        val out = ArrayList<Byte>()
        var carry = 0
        for (chunk in listOf(0 until 3, 3 until 5, 5 until 10, 10 until 12)) {
            val len = chunk.last - chunk.first + 1
            System.arraycopy(stream, chunk.first, buf, carry, len)
            val total = carry + len
            val aligned = alignedFrameBytes(total)
            for (i in 0 until aligned) out += buf[i]
            carry = carryRemainder(buf, aligned, total - aligned)
        }
        assertEquals(0, carry)
        assertEquals(stream.toList(), out)
    }
}
