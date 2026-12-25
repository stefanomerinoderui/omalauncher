package dev.omalauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenProgramsTest {
    private val windows = listOf("steam:main", "steam:friends", "game:main")

    private fun hidden(vararg names: String) = hiddenPrograms(windows, names.toSet()) { it.substringBefore(':') }

    @Test fun aProgramIsHiddenOnceAllItsWindowsAre() {
        assertEquals(setOf("steam"), hidden("steam:main", "steam:friends"))
        assertEquals(setOf("steam", "game"), hidden("steam:main", "steam:friends", "game:main"))
    }

    @Test fun oneWindowOnScreenKeepsTheProgramDrawing() {
        assertEquals(emptySet<Any>(), hidden("steam:friends"))
        assertEquals(setOf("game"), hidden("steam:main", "game:main"))
    }
}
