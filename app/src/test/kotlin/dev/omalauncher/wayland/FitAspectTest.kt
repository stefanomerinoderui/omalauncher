package dev.omalauncher.wayland

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class FitAspectTest {
    @Test fun aSquareishPictureIsPillarboxedOnAWideScreen() {
        assertArrayEquals(intArrayOf(756, 0, 1200, 900), fitAspect(2712, 900, 800f, 600f))
    }

    @Test fun aWidePictureIsLetterboxedOnATallBox() {
        assertArrayEquals(intArrayOf(0, 150, 1000, 500), fitAspect(1000, 800, 2f, 1f))
    }

    @Test fun anAlmostMatchingAspectFillsTheBox() {
        assertArrayEquals(intArrayOf(0, 0, 2712, 1220), fitAspect(2712, 1220, 2816f, 1280f))
    }

    @Test fun anUnknownContentSizeFillsTheBox() {
        assertArrayEquals(intArrayOf(0, 0, 640, 480), fitAspect(640, 480, 0f, 0f))
    }

    @Test
    fun aSinglePixelStretchedBehindAGameFillsItsBox() {
        assertArrayEquals(intArrayOf(0, 0, 2712, 1220), fitAspect(2712, 1220, 1f, 1f))
    }
}
