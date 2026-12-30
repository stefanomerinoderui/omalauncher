package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowAppTest {
    private fun app(
        id: String,
        x86: Boolean = false,
        own: Boolean = false,
    ) = LinuxApp(id, id, terminal = false, id = id, wmClass = "steam", x86 = x86, own = own)

    private val packaged = app("steam", x86 = true)
    private val handMade = app("steam-fex", own = true)
    private val tracker = LaunchTracker()

    private fun shown(vararg apps: LinuxApp) = apps.toList().ofWindow("steam", tracker::lastLaunch)?.id

    @Test fun theUsersOwnEntryWinsOverAPackages() = assertEquals("steam-fex", shown(packaged, handMade))

    @Test fun aNativeAppWinsOverAnX86One() = assertEquals("steam-arm", shown(packaged, app("steam-arm")))

    @Test
    fun theOneLaunchedLastWins() {
        tracker.launched("steam")
        assertEquals("steam", shown(packaged, handMade))
        tracker.launched("steam-fex")
        tracker.windowSeen("steam-fex")
        assertEquals("steam-fex", shown(packaged, handMade))
    }

    @Test fun anotherClassHasNoApp() = assertNull(listOf(packaged).ofWindow("foot", tracker::lastLaunch))

    @Test
    fun aSteamShortcutOwnsItsGamesWindow() {
        val shortcut = LinuxApp("Deep Rock Galactic", "steam-fex -silent steam://rungameid/548430", terminal = false, id = "Deep Rock Galactic", wmClass = null)
        assertEquals(shortcut, listOf(packaged, shortcut).ofWindow("steam_app_548430", tracker::lastLaunch))
        assertNull(listOf(packaged, shortcut).ofWindow("steam_app_54843", tracker::lastLaunch))
    }
}
