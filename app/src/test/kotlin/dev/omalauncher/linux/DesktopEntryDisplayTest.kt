package dev.omalauncher.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopEntryDisplayTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(extra: String): LinuxApp? {
        val f = File(tmp.root, "game.desktop")
        f.writeText("[Desktop Entry]\nType=Application\nName=Game\nExec=game\n$extra\n")
        return parseDesktopEntry(f)
    }

    @Test
    fun readsOrientationAndFullscreen() {
        val app = entry("X-Omalauncher-Orientation=Landscape\nX-Omalauncher-Fullscreen=true")!!
        assertEquals(AppOrientation.LANDSCAPE, app.orientation)
        assertTrue(app.fullscreen)
    }

    @Test
    fun unknownValuesChangeNothing() {
        val app = entry("X-Omalauncher-Orientation=sideways")!!
        assertNull(app.orientation)
        assertEquals(false, app.fullscreen)
    }

    @Test
    fun readsFexCacheKey() {
        assertTrue(entry("X-Omalauncher-FexCache=true")!!.fexCache)
        assertEquals(false, entry("")!!.fexCache)
    }

    @Test
    fun readsPadKey() {
        assertTrue(entry("X-Omalauncher-Pad=true")!!.pad)
        assertEquals(false, entry("")!!.pad)
    }

    @Test
    fun readsFloatKey() {
        assertTrue(entry("X-Omalauncher-Float=true")!!.floating)
        assertTrue(entry("X-Omalauncher-FastMemory=true")!!.fastMemory)
        assertTrue(entry("X-Omalauncher-FastX87=true")!!.fastX87)
        assertEquals(false, entry("")!!.floating)
    }

    @Test
    fun readsStatsKey() {
        assertTrue(entry("X-Omalauncher-Stats=true")!!.stats)
        assertEquals(false, entry("")!!.stats)
    }

    @Test
    fun shaderIndicatorDefaultsOnUnlessDisabled() {
        assertTrue(entry("")!!.shaders)
        assertTrue(entry("X-Omalauncher-Shaders=true")!!.shaders)
        assertEquals(false, entry("X-Omalauncher-Shaders=false")!!.shaders)
    }

    private fun autostart(vararg entries: Pair<String, String>): List<String> {
        val dir = File(tmp.root, "autostart").apply { mkdirs() }
        for ((name, body) in entries) File(dir, name).writeText("[Desktop Entry]\nType=Application\n$body\n")
        return autostartCommands(dir)
    }

    @Test
    fun autostartRunsEntriesInNameOrderWithoutFieldCodes() {
        val commands = autostart("b.desktop" to "Exec=second %U", "a.desktop" to "Exec=first", "c.desktop" to "NoDisplay=true\nExec=hidden-from-menu")
        assertEquals(listOf("first", "second", "hidden-from-menu"), commands)
    }

    @Test
    fun autostartSkipsDisabledEntries() {
        val commands = autostart("a.desktop" to "Hidden=true\nExec=x", "b.desktop" to "X-GNOME-Autostart-enabled=false\nExec=y", "c.desktop" to "Name=No exec")
        assertEquals(emptyList<String>(), commands)
    }

    @Test
    fun autostartOfMissingDirectoryIsEmpty() {
        assertEquals(emptyList<String>(), autostartCommands(File(tmp.root, "none")))
    }
}
