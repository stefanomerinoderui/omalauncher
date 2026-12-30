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

    companion object {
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
}
