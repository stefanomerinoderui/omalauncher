package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HardwareScaleTest {
    private val fullScreen = intArrayOf(0, 0, 2712, 1220)

    @Test
    fun aSmallerBufferFillingTheViewIsLeftToTheDisplay() {
        val scale = hardwareScale(fullScreen, 1356, 610, 2712, 1220)!!
        assertEquals(listOf(1356, 610, 0, 0), listOf(scale.bufferWidth, scale.bufferHeight, scale.x, scale.y))
    }

    @Test
    fun aSinglePixelIsNot() {
        assertNull(hardwareScale(intArrayOf(0, 0, 1000, 1000), 1, 1, 1000, 1000))
    }

    @Test
    fun aBufferOfTheViewsSizeOrLargerIsNot() {
        assertNull(hardwareScale(fullScreen, 2712, 1220, 2712, 1220))
        assertNull(hardwareScale(fullScreen, 2800, 1220, 2712, 1220))
    }

    @Test
    fun aWindowAFewPixelsShortAfterDividingByTheScaleStillIs() {
        assertNotNull(hardwareScale(intArrayOf(1, 0, 1218, 2427), 406, 809, 1220, 2429))
    }

    @Test
    fun aPillarboxedLayerKeepsItsBarsInTheSmallBuffer() {
        val scale = hardwareScale(intArrayOf(272, 0, 2168, 1220), 1280, 720, 2712, 1220)!!
        assertEquals(listOf(1601, 720, 161, 0), listOf(scale.bufferWidth, scale.bufferHeight, scale.x, scale.y))
    }

    @Test
    fun aLetterboxedLayerKeepsItsBarsInTheSmallBuffer() {
        val scale = hardwareScale(intArrayOf(0, 300, 1200, 675), 600, 338, 1200, 1275)!!
        assertEquals(listOf(600, 638, 0, 150), listOf(scale.bufferWidth, scale.bufferHeight, scale.x, scale.y))
    }

    @Test
    fun aLayerStretchedDifferentlyInWidthAndHeightIsNot() {
        assertNull(hardwareScale(intArrayOf(0, 0, 2712, 1220), 1356, 800, 2712, 1220))
    }

    @Test
    fun aLayerPastTheViewIsNot() {
        assertNull(hardwareScale(intArrayOf(700, 0, 2168, 1220), 1084, 610, 2712, 1220))
    }
}
