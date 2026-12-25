package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class FexVersionTest {
    private val assets = File("src/main/assets/fex")
    private val script = File(assets, "install.sh").readText()

    private fun versionWrittenByScript(): String {
        val functions = script.substringAfter("\nversion() {").substringBefore("\n}")
        val commit = script.lineSequence().first { it.startsWith("COMMIT=") }
        val process =
            ProcessBuilder("sh", "-c", "HERE='${assets.absolutePath}'\n$commit\nversion() {$functions\n}\nversion")
                .redirectErrorStream(true)
                .start()
        return process.inputStream
            .bufferedReader()
            .readText()
            .trim()
            .also { assertEquals(0, process.waitFor()) }
    }

    @Test
    fun theLauncherExpectsWhatTheInstallScriptWrites() {
        assertEquals(versionWrittenByScript(), fexVersion(script, assets.list()!!.toList()))
    }

    @Test
    fun aNewPatchChangesTheVersion() {
        assertEquals("abc\n0001-a.patch\n0002-b.patch", fexVersion("set -eu\nCOMMIT=abc\n", listOf("0002-b.patch", "install.sh", "0001-a.patch")))
    }

    @Test
    fun aScriptWithoutACommitIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { fexVersion("set -eu\n", emptyList()) }
    }
}
