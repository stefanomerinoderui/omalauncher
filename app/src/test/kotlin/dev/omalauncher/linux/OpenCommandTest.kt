package dev.omalauncher.linux

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCommandTest {
    private val game = LinuxApp("Rocket League", "rl", terminal = false, id = "rocket-league", wmClass = "rl.exe", icon = null)
    private val monitor = LinuxApp("btop++", "btop", terminal = true, id = "btop", wmClass = null, icon = null)
    private val opened = ArrayList<LinuxApp>()
    private val command = OpenCommand({ listOf(monitor, game).named(it) }, opened::add)

    private fun run(vararg args: String) = runBlocking { command.run(args.toList()) }

    @Test fun anAppOpensByIdNameOrDesktopFile() {
        for (query in listOf("rocket-league", "ROCKET league", "rocket-league.desktop", "/usr/share/applications/rocket-league.desktop")) {
            opened.clear()
            val answer = run(query)
            assertTrue(query, answer is PhoneBridge.Answer.Ok)
            assertEquals(query, listOf(game), opened)
        }
    }

    @Test fun anUnknownAppOpensNothing() {
        assertTrue(run("steam") is PhoneBridge.Answer.Error)
        assertTrue(run() is PhoneBridge.Answer.Usage)
        assertEquals(emptyList<LinuxApp>(), opened)
    }
}
