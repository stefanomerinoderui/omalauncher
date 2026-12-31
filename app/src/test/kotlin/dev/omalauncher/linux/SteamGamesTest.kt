package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SteamGamesTest {
    @get:Rule
    val proc = TemporaryFolder()

    private fun gameOf(vararg environment: String): String? {
        val pid = 1 + proc.root.list().orEmpty().size
        File(proc.newFolder(pid.toString()), "environ").writeText(environment.joinToString("") { "$it\u0000" })
        return steamGameWindowOf(pid, proc.root)
    }

    @Test
    fun aGamesProcessNamesItsWindow() = assertEquals("steam_app_541670", gameOf("HOME=/root", "SteamAppId=541670", "SteamGameId=541670"))

    @Test
    fun otherProgramsAreNoGames() {
        assertNull(gameOf("HOME=/root"))
        assertNull(gameOf("SteamAppId=0"))
        assertNull(gameOf("SteamAppId="))
        assertNull(gameOf("SteamAppId=default"))
        assertNull(gameOf("NOTE=SteamAppId=541670"))
        assertNull(steamGameWindowOf(0, proc.root))
        assertNull(steamGameWindowOf(999, proc.root))
    }

    private val shortcut = LinuxApp("Game", "steam-fex -silent steam://rungameid/541670", terminal = false, id = "game", wmClass = null)

    @Test
    fun aSteamGameOpensInLandscapeUnlessItsDesktopFileSaysOtherwise() {
        assertEquals(AppOrientation.LANDSCAPE, shortcut.defaultDisplay().orientation)
        assertEquals(AppOrientation.PORTRAIT, shortcut.copy(orientation = AppOrientation.PORTRAIT).defaultDisplay().orientation)
        assertNull(shortcut.copy(exec = "steam-fex -silent").defaultDisplay().orientation)
    }
}
