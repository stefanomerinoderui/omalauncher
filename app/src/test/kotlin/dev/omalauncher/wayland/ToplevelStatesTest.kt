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
    fun versionOneIsMaximizedWhileWindowed() {
        assertEquals(listOf(1), toplevelStates(active = false, version = 1, fullscreen = false))
    }
}
