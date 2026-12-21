package dev.omalauncher.wayland

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareScaleTest {
    private val fullScreen = intArrayOf(0, 0, 2712, 1220)

    @Test
    fun aSmallerBufferFillingTheViewIsLeftToTheDisplay() {
        assertTrue(scalesInHardware(fullScreen, 1356, 610, 2712, 1220))
    }

    @Test
    fun aBufferOfTheViewsSizeOrLargerIsNot() {
        assertFalse(scalesInHardware(fullScreen, 2712, 1220, 2712, 1220))
        assertFalse(scalesInHardware(fullScreen, 2800, 1220, 2712, 1220))
    }

    @Test
    fun aWindowAFewPixelsShortAfterDividingByTheScaleStillIs() {
        assertTrue(scalesInHardware(intArrayOf(1, 0, 1218, 2427), 406, 809, 1220, 2429))
    }

    @Test
    fun aLetterboxedLayerIsNot() {
        assertFalse(scalesInHardware(intArrayOf(272, 0, 2168, 1220), 1280, 720, 2712, 1220))
    }
}
