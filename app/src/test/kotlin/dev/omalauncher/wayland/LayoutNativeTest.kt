package dev.omalauncher.wayland

import dev.omalauncher.HostNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

private const val RGBA = 0
private const val BGRA = 1
private const val TEN_BITS = 2
private const val HDR10 = 3

class LayoutNativeTest {
    private fun rgba(
        pixel: Long,
        layout: Int,
    ) = "%08x".format(LayoutNative.toRgba(pixel.toInt(), layout))

    private fun tenBits(
        red: Int,
        green: Int,
        blue: Int,
    ) = (red or (green shl 10) or (blue shl 20)).toLong()

    @Test
    fun eightBitPicturesOnlyBecomeOpaque() {
        assertEquals("ff112233", rgba(0x00112233, RGBA))
        assertEquals("ff332211", rgba(0x00112233, BGRA))
    }

    @Test
    fun tenBitsKeepTheirUpperEight() {
        assertEquals("ffff8000", rgba(tenBits(0, 512, 1023), TEN_BITS))
        assertEquals("ff0000ff", rgba(tenBits(1023, 0, 0), TEN_BITS))
    }

    @Test
    fun hdrWhiteAtPaperBrightnessIsWhiteAndBrighterStaysWhite() {
        val paperWhite = 594
        assertEquals("ff000000", rgba(tenBits(0, 0, 0), HDR10))
        assertEquals("ffffffff", rgba(tenBits(paperWhite, paperWhite, paperWhite), HDR10))
        assertEquals("ffffffff", rgba(tenBits(1023, 1023, 1023), HDR10))
        val levels = (0..1023).map { LayoutNative.toRgba(it, HDR10) and 0xff }
        assertTrue(levels.zipWithNext().all { (darker, lighter) -> darker <= lighter })
    }

    private fun scrgb(
        red: Int,
        green: Int,
        blue: Int,
    ) = "%08x".format(LayoutNative.scrgbToRgba(red.toLong() or (green.toLong() shl 16) or (blue.toLong() shl 32)))

    @Test
    fun scrgbCountsOneAs80NitsAndIsWhiteFrom203() {
        assertEquals("ff000000", scrgb(0, 0, 0))
        assertEquals("ffa8a8a8", scrgb(HALF_ONE, HALF_ONE, HALF_ONE))
        assertEquals("ffffffff", scrgb(HALF_203_NITS, HALF_203_NITS, HALF_203_NITS))
        assertEquals("ff0000ff", scrgb(HALF_LARGEST, 0, 0))
        assertEquals("ffff0000", scrgb(0, 0, HALF_INFINITY))
    }

    @Test
    fun scrgbColoursOutsideTheScreensRangeAreCut() {
        assertEquals("ff000000", scrgb(HALF_MINUS_ONE, HALF_NAN, HALF_SMALLEST))
        val brighter = (0..HALF_INFINITY).map { LayoutNative.scrgbToRgba(it.toLong()) and 0xff }
        assertTrue(brighter.zipWithNext().all { (darker, lighter) -> darker <= lighter })
    }

    private companion object {
        const val HALF_ONE = 0x3c00
        const val HALF_203_NITS = 0x4114
        const val HALF_LARGEST = 0x7bff
        const val HALF_INFINITY = 0x7c00
        const val HALF_NAN = 0x7e00
        const val HALF_SMALLEST = 0x0001
        const val HALF_MINUS_ONE = 0xbc00

        @BeforeClass
        @JvmStatic
        fun build() = HostNative.load("layout.c", extra = listOf("src/test/cpp/layout_jni.c"))
    }
}

internal object LayoutNative {
    @JvmStatic
    external fun toRgba(
        pixel: Int,
        layout: Int,
    ): Int

    @JvmStatic
    external fun scrgbToRgba(pixel: Long): Int
}
