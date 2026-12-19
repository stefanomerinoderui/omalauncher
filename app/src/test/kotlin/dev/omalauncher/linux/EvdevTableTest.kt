package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class EvdevTableTest {
    @get:Rule val tmp = TemporaryFolder()

    private val evdev = File("../patches/proot/evdev")

    private fun run(vararg command: String): Pair<Int, String>? =
        try {
            val p = ProcessBuilder(*command).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor() to text
        } catch (e: IOException) {
            null
        }

    @Test
    fun theFakePadAnswersTheIoctlsSdlAndWineAsk() {
        assumeTrue("run from the app module", File(evdev, "evdev.c").isFile)
        val include = tmp.newFolder("include", "syscall")
        File(evdev, "evdev.h").copyTo(File(include, "evdev.h"))
        val binary = File(tmp.root, "evdev-check")
        val built = run("cc", "-Wall", "-Wextra", "-I${include.parent}", "-o", binary.path, File(evdev, "evdev.c").path, File(evdev, "evdev_check.c").path)
        assumeTrue("no C compiler", built != null)
        if (built!!.first != 0) fail("evdev.c doesn't build:\n${built.second}")
        val result = run(binary.path)!!
        assertEquals(result.second, 0, result.first)
    }
}
