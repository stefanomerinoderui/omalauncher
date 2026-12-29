package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameStatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(
        path: String,
        text: String = "",
    ) = File(tmp.root, path).apply { parentFile!!.mkdirs() }.writeText(text)

    @Test
    fun dxvkCountsFramesItselfWithoutMangoHud() {
        assertEquals(listOf("DXVK_HUD=fps,compiler"), statsEnv(tmp.root, stats = true, shaders = true))
        assertEquals(listOf("DXVK_HUD=fps"), statsEnv(tmp.root, stats = true, shaders = false))
        assertEquals(listOf("DXVK_HUD=compiler"), statsEnv(tmp.root, stats = false, shaders = true))
        assertEquals(listOf("DXVK_HUD="), statsEnv(tmp.root, stats = false, shaders = false))
    }

    @Test
    fun mangoHudShowsTheRest() {
        file("usr/bin/mangohud")
        assertEquals(listOf("DXVK_HUD=compiler", "MANGOHUD=1"), statsEnv(tmp.root, stats = true, shaders = true))
        assertEquals(listOf("DXVK_HUD=", "MANGOHUD=1"), statsEnv(tmp.root, stats = true, shaders = false))
        assertEquals(listOf("DXVK_HUD=compiler"), statsEnv(tmp.root, stats = false, shaders = true))
        assertEquals(listOf("DXVK_HUD="), statsEnv(tmp.root, stats = false, shaders = false))
        assertEquals(
            listOf("MANGOHUD_CONFIGFILE=/root/.config/omalauncher/mangohud/game.conf"),
            HudConfig(tmp.root).start("game", visible = true, textSize = null),
        )
        val lines = written().lines()
        assertTrue("vram" in lines)
        assertTrue("swap" in lines)
        assertTrue("fps_metrics=avg,0.01,0.001" in lines)
    }

    @Test
    fun theUsersMangoHudSettingsStayApartFromWhatWasChosen() {
        file("root/.config/MangoHud/MangoHud.conf", "font_size=12\nram\n")
        val hud = HudConfig(tmp.root)
        hud.start("game", visible = true, textSize = null)
        assertEquals("font_size=12\nram\n", written())
        hud.update("game", visible = false, textSize = 20)
        assertEquals("ram\nfont_size=20\nno_display\n", written())
    }

    @Test
    fun aProgramStartedWithoutSettingsGetsNoFileLater() {
        HudConfig(tmp.root).update("game", visible = true, textSize = 20)
        assertFalse(File(tmp.root, "root/.config/omalauncher/mangohud/game.conf").exists())
    }

    @Test
    fun textSizeStepsFromTheUsersOneWithinBounds() {
        file("root/.config/MangoHud/MangoHud.conf", "font_size = 12\n")
        val hud = HudConfig(tmp.root)
        assertEquals(14, hud.resized(null, 1))
        assertEquals(8, hud.resized(8, -1))
        assertEquals(48, hud.resized(48, 1))
    }

    private fun written() = File(tmp.root, "root/.config/omalauncher/mangohud/game.conf").readText()
}
