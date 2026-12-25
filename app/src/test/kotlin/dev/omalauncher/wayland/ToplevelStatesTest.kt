package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class ToplevelStatesTest {
    @Test
    fun tiledWhileWindowed() {
        assertEquals(listOf(4, 5, 6, 7, 8), toplevelStates(active = true, version = 3, fullscreen = false))
    }

    @Test
    fun fullscreenReplacesTiled() {
        assertEquals(listOf(4, 2), toplevelStates(active = true, version = 3, fullscreen = true))
        assertEquals(listOf(2), toplevelStates(active = false, version = 1, fullscreen = true))
    }

    @Test
    fun onlyNewClientsHearThatTheyAreSuspended() {
        assertEquals(listOf(5, 6, 7, 8, 9), toplevelStates(active = false, version = 6, fullscreen = false, suspended = true))
        assertEquals(listOf(2), toplevelStates(active = false, version = 5, fullscreen = true, suspended = true))
    }

    @Test
    fun versionOneIsMaximizedWhileWindowed() {
        assertEquals(listOf(1), toplevelStates(active = false, version = 1, fullscreen = false))
    }
}
