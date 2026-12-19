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
}
