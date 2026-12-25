package dev.omalauncher.linux

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

class FexPacmanScriptTest {
    private val script = File("src/main/assets/fex/fexpacman.sh")
    private lateinit var dir: File

    @Before fun setUp() {
        dir = createTempDirectory("fexpacman").toFile().canonicalFile
        File(dir, "home/.fex-emu").mkdirs()
        File(dir, "bin").mkdirs()
        File(dir, "bin/pacman").apply {
            writeText("#!/bin/sh\necho \"\$*\"\n")
            setExecutable(true)
        }
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun linked(vararg args: String): Boolean {
        val marker = File(dir, "linked").apply { delete() }
        File(dir, "fexlinks.sh").writeText("touch '${marker.path}'\n")
        run(*args)
        return marker.exists()
    }

    @Test fun relinksAfterInstallsAndRemovalsOnly() {
        for (op in listOf("-S", "-Syu", "-R", "-U")) assertTrue(op, linked(op, "pkg"))
        for (op in listOf("-Ss", "-Si", "-Q")) assertFalse(op, linked(op, "pkg"))
        assertFalse(linked("-Sy"))
    }

    @Test fun keepsPacmansExitCode() {
        File(dir, "bin/pacman").writeText("#!/bin/sh\nexit 3\n")
        assertFalse(linked("-S", "pkg"))
        assertEquals(3, exit)
    }

    private var exit = 0

    private fun run(vararg args: String): String {
        val p =
            ProcessBuilder(listOf("sh", script.absolutePath) + args)
                .apply {
                    environment()["HOME"] = File(dir, "home").path
                    environment()["FEXLINKS"] = File(dir, "fexlinks.sh").path
                    environment()["PATH"] = "${File(dir, "bin").path}:${System.getenv("PATH")}"
                }.redirectErrorStream(true)
                .start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        exit = p.exitValue()
        return out
    }

    @Test fun queriesDoNotGetNoscriptlet() {
        assertFalse(run("-Q").contains("--noscriptlet"))
        assertFalse(run("-Qi", "steam").contains("--noscriptlet"))
    }

    @Test fun installsRemovalsAndUpgradesGetNoscriptlet() {
        for (op in listOf("-S", "-Syu", "-R", "-Rns", "-U", "--sync")) {
            assertTrue(op, run(op, "pkg").contains("--noscriptlet"))
        }
    }
}
