package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class CursorScaleTest {
    @Test fun aTinyCursorGrowsWithTheScreen() = assertEquals(3f, cursorScale(height = 32, windowScale = 1f, outputScale = 3))

    @Test fun aCursorMadeForTheScreenStays() = assertEquals(1f, cursorScale(height = 64, windowScale = 1f, outputScale = 3))

    @Test fun aCursorFollowsItsWindow() = assertEquals(3f, cursorScale(height = 24, windowScale = 3f, outputScale = 3))
}
