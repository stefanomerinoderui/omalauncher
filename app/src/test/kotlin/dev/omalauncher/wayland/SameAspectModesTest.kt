package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SameAspectModesTest {
    private val modes = sameAspectModes(2712, 1220)

    @Test fun halfTheScreenIsOffered() {
        assertTrue(modes.contains(1356 to 610))
    }

    @Test fun everyModeKeepsTheScreensAspect() {
        for ((w, h) in modes) assertEquals(2712.0 / 1220, w.toDouble() / h, 0.01)
    }

    @Test fun theFullSizeIsLeftToTheCurrentMode() {
        assertFalse(modes.contains(2712 to 1220))
    }

    @Test fun tinyModesAreSkipped() {
        assertTrue(modes.all { (w, h) -> w >= 640 && h >= 288 })
    }
}
