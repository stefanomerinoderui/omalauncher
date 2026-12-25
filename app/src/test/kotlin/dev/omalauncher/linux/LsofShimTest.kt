package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

class LsofShimTest {
    @get:Rule val dir = TemporaryFolder()

    private val source = File("src/main/assets/lsof-shim.c")
    private val wrapper = File("src/main/assets/lsof-shim.sh")
    private lateinit var binary: File

    @Before fun setUp() {
        binary = File(dir.root, "lib/lsof")
    }

    private fun run(
        vararg args: String,
        exe: File = wrapper,
        env: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val cmd = if (exe == wrapper) listOf("sh", wrapper.absolutePath) + args else listOf(exe.absolutePath) + args
        val process =
            ProcessBuilder(cmd)
                .apply {
                    environment()["LSOF_SHIM_SRC"] = source.absolutePath
                    environment()["LSOF_SHIM_BIN"] = binary.absolutePath
                    environment().putAll(env)
                }.redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return process.exitValue() to output
    }

    @Test fun answersSteamsSocketLookupAndTerseAndTableQueries() {
        val pid = ProcessHandle.current().pid()
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            Socket("127.0.0.1", port).use { client ->
                server.accept().use { accepted ->
                    assertTrue(accepted.isConnected)
                    val (code, out) = run("-P", "-F", "pRufn", "-i", "TCP@127.0.0.1:$port")
                    assertEquals(out, 0, code)
                    assertTrue(out, "p$pid\n" in out)
                    assertTrue(out, "n127.0.0.1:$port\n" in out)
                    assertTrue(out, "n127.0.0.1:${client.localPort}->127.0.0.1:$port\n" in out)

                    val (tCode, tOut) = run("-t", "-i", ":$port")
                    assertEquals(tOut, 0, tCode)
                    assertEquals(listOf(pid.toString()), tOut.trim().lines())

                    val (tblCode, tblOut) = run("-P", "-n", "-i", ":$port")
                    assertEquals(tblOut, 0, tblCode)
                    assertTrue(tblOut, "127.0.0.1:$port (LISTEN)" in tblOut)
                    assertTrue(tblOut, "ESTABLISHED" in tblOut)
                }
            }
        }
    }

    @Test fun unusedPortExitsNonZero() {
        val freePort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val (code, _) = run("-P", "-F", "p", "-i", "TCP@127.0.0.1:$freePort")
        assertEquals(1, code)
    }

    @Test fun nonNetworkArgumentsGoToTheSavedOrSystemLsof() {
        run("-i", ":1")
        assertTrue(binary.canExecute())

        val systemFake =
            File(dir.root, "system-lsof").apply {
                writeText("#!/bin/sh\necho \"system \$*\"\n")
                setExecutable(true)
            }
        val (sysCode, sysOut) = run("/tmp/somefile", exe = binary, env = mapOf("LSOF_REAL" to systemFake.absolutePath))
        assertEquals(0, sysCode)
        assertEquals("system /tmp/somefile\n", sysOut)

        val copied = File(dir.root, "guest/lsof").apply { parentFile!!.mkdirs() }
        binary.copyTo(copied, overwrite = true)
        copied.setExecutable(true)
        File(dir.root, "guest/lsof.real").apply {
            writeText("#!/bin/sh\necho \"real \$*\"\n")
            setExecutable(true)
        }
        val (realCode, realOut) = run("-p", "1", exe = copied, env = mapOf("LSOF_REAL" to systemFake.absolutePath))
        assertEquals(0, realCode)
        assertEquals("real -p 1\n", realOut)
    }
}
