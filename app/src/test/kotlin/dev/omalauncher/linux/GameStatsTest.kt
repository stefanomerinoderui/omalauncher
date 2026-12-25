package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameStatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String) = File(tmp.root, path).apply { parentFile!!.mkdirs() }.writeText("")

    @Test
    fun dxvkCountsFramesItselfWithoutMangoHud() {
        assertEquals(listOf("DXVK_HUD=fps,compiler"), statsEnv(tmp.root))
    }

    @Test
    fun mangoHudShowsTheRest() {
        file("usr/bin/mangohud")
        val env = statsEnv(tmp.root)
        assertTrue("DXVK_HUD=compiler" in env)
        assertTrue("MANGOHUD=1" in env)
        assertTrue(env.any { it.startsWith("MANGOHUD_CONFIG=") && "swap" in it })
    }

    @Test
    fun theUsersMangoHudSettingsStay() {
        file("usr/bin/mangohud")
        file("root/.config/MangoHud/MangoHud.conf")
        assertEquals(listOf("DXVK_HUD=compiler", "MANGOHUD=1"), statsEnv(tmp.root))
    }
}
