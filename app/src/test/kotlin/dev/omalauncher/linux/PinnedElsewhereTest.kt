package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PinnedElsewhereTest {
    @get:Rule val tmp = TemporaryFolder()

    private val affinity = File("../patches/proot/affinity")

    private fun run(vararg command: String): Pair<Int, String>? =
        try {
            val p = ProcessBuilder(*command).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor() to text
        } catch (e: IOException) {
            null
        }

    @Test
    fun onlyThreadsKeptOnTheirTracersCpuCountAsPinned() {
        assumeTrue("run from the app module", File(affinity, "pinned_elsewhere.c").isFile)
        val include = tmp.newFolder("include", "tracee")
        File(affinity, "pinned_elsewhere.h").copyTo(File(include, "pinned_elsewhere.h"))
        val binary = File(tmp.root, "pinned-elsewhere-check")
        val built =
            run(
                "cc",
                "-Wall",
                "-Wextra",
                "-I${include.parent}",
                "-o",
                binary.path,
                File(affinity, "pinned_elsewhere.c").path,
                File(affinity, "pinned_elsewhere_check.c").path,
            )
        assumeTrue("no C compiler", built != null)
        if (built!!.first != 0) fail("pinned_elsewhere.c doesn't build:\n${built.second}")
        val result = run(binary.path)!!
        assumeTrue("processes can't be traced here", result.first != CANNOT_TRACE)
        assertEquals(result.second, 0, result.first)
    }

    private companion object {
        const val CANNOT_TRACE = 77
    }
}
