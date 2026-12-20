package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ForeignElfTest {
    @get:Rule val tmp = TemporaryFolder()

    private val foreign = File("../patches/proot/foreign")

    private fun run(vararg command: String): Pair<Int, String>? =
        try {
            val p = ProcessBuilder(*command).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor() to text
        } catch (e: IOException) {
            null
        }

    @Test
    fun onlyX86ProgramsGoToTheRunner() {
        assumeTrue("run from the app module", File(foreign, "foreign_elf.c").isFile)
        val include = tmp.newFolder("include", "syscall")
        File(foreign, "foreign_elf.h").copyTo(File(include, "foreign_elf.h"))
        val binary = File(tmp.root, "foreign-check")
        val built = run("cc", "-Wall", "-Wextra", "-I${include.parent}", "-o", binary.path, File(foreign, "foreign_elf.c").path, File(foreign, "foreign_check.c").path)
        assumeTrue("no C compiler", built != null)
        if (built!!.first != 0) fail("foreign_elf.c doesn't build:\n${built.second}")
        val result = run(binary.path)!!
        assertEquals(result.second, 0, result.first)
    }
}
