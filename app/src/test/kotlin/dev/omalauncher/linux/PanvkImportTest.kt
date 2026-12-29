package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PanvkImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val layer = File("../scripts/mesa/wsi-layer")

    private fun run(vararg command: String): Pair<Int, String>? =
        try {
            val p = ProcessBuilder(*command).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor() to text
        } catch (e: IOException) {
            null
        }

    @Test
    fun onlyTheLaunchersBuffersAreSharedTheWayAndroidDoes() {
        val check = File(layer, "panvk_import_check.c")
        assumeTrue("run from the app module", check.isFile)
        val binary = File(tmp.root, "panvk-import-check")
        val built = run("cc", "-Wall", "-Wextra", "-pthread", "-o", binary.path, check.path)
        assumeTrue("no C compiler", built != null)
        if (built!!.first != 0) fail("panvk_import.h doesn't build:\n${built.second}")
        val result = run(binary.path)!!
        assertEquals(result.second, 0, result.first)
    }
}
