package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppImagesTest {
    @get:Rule val dir = TemporaryFolder()

    private val filesDir by lazy { dir.newFolder("files") }
    private val home by lazy { File(filesDir, "arch/root").apply { mkdirs() } }
    private val phone by lazy { dir.newFolder("sdcard") }

    private fun image(
        name: String,
        machine: Int,
        magic: String = "AI\u0002",
        parent: File = phone,
    ): File {
        val header = ByteArray(64)
        "\u007fELF".forEachIndexed { i, c -> header[i] = c.code.toByte() }
        magic.forEachIndexed { i, c -> header[8 + i] = c.code.toByte() }
        header[18] = machine.toByte()
        return File(parent, name).apply { writeBytes(header) }
    }

    @Test
    fun knowsAnAppImageByItsContent() {
        assertTrue(appImageOf(image("a", machine = 62))!!.x86)
        assertFalse(appImageOf(image("b.AppImage", machine = 183))!!.x86)
        assertNull(appImageOf(image("program", machine = 62, magic = "")))
        assertNull(appImageOf(File(phone, "short.AppImage").apply { writeText("AI") }))
        assertNull(appImageOf(File(phone, "missing")))
    }

    @Test
    fun oneInLinuxRunsWhereItIs() {
        val file = image("My App.AppImage", machine = 183, parent = home)
        val app = AppImages(filesDir, home).program("/root/My App.AppImage", file, AppImage(x86 = false))
        assertEquals("My App", app.name)
        assertTrue(app.exec, app.exec.endsWith(shellQuote("/root/My App.AppImage")))
        assertTrue(file.canExecute())
    }

    @Test
    fun oneOnSharedStorageRunsFromACopyThatFollowsIt() {
        val file = image("tool.AppImage", machine = 62)
        val images = AppImages(filesDir, home)
        val app = images.program("/sdcard/tool.AppImage", file, AppImage(x86 = true))
        val copy = File(home, ".cache/omalauncher/appimages/tool.AppImage")
        assertTrue(app.exec, app.exec.endsWith(shellQuote("/root/.cache/omalauncher/appimages/tool.AppImage")))
        assertTrue(copy.canExecute())
        assertFalse(file.canExecute())

        file.appendText("a new version")
        images.program("/sdcard/tool.AppImage", file, AppImage(x86 = true))
        assertEquals(file.length(), copy.length())
        assertEquals(listOf(copy.name), copy.parentFile!!.list()!!.toList())
    }
}
