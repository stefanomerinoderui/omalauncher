package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DOLBY_VISION = 1
private const val HDR10 = 2
private const val HLG = 3

class HdrFramesTest {
    @Test
    fun onlyAScreenWithHdr10ShowsHdr() {
        assertTrue(showsHdr10(intArrayOf(DOLBY_VISION, HDR10, HLG)))
        assertFalse(showsHdr10(intArrayOf(DOLBY_VISION, HLG)))
        assertFalse(showsHdr10(IntArray(0)))
    }

    @Test
    fun hdrIsOfferedOnlyTogetherWithTenBits() {
        assertEquals(0, shownFormats(tenBits = false, scrgb = false, hdr = true))
        assertEquals(1, shownFormats(tenBits = true, scrgb = false, hdr = false))
        assertEquals(3, shownFormats(tenBits = true, scrgb = false, hdr = true))
    }

    @Test
    fun scrgbIsOfferedOnlyWithHdrOn() {
        assertEquals(1, shownFormats(tenBits = true, scrgb = true, hdr = false))
        assertEquals(7, shownFormats(tenBits = true, scrgb = true, hdr = true))
    }

    @Test
    fun aScreenThatDoesNotTellItsPeakGetsACommonOne() {
        assertEquals(1000, peakNits(1000f))
        assertEquals(500, peakNits(-1f))
        assertEquals(500, peakNits(0f))
    }
}
