package dev.omalauncher.wayland

import dev.omalauncher.HostNative
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test

class BlitNativeTest {
    private fun hex(pixels: IntArray) = pixels.map { "%08x".format(it) }

    private fun blit(
        screen: Long,
        pixel: Long,
        opaque: Boolean = false,
        alpha: Int = 255,
        translucent: Boolean = false,
    ): String {
        val out = intArrayOf(screen.toInt())
        BlitNative.blit(out, 1, translucent, intArrayOf(pixel.toInt()), 1, 1, intArrayOf(0, 0, 1, 1), opaque, alpha)
        return hex(out).single()
    }

    @Test
    fun aPixelStretchesOverItsRectangleOnly() {
        val screen = IntArray(16) { 0xff000000.toInt() }
        BlitNative.blit(screen, 4, false, intArrayOf(0xff0000ff.toInt()), 1, 1, intArrayOf(1, 1, 2, 3), false, 255)
        val painted = screen.indices.filter { screen[it] == 0xff0000ff.toInt() }
        assertEquals(listOf(5, 6, 9, 10, 13, 14), painted)
    }

    @Test
    fun withoutFadingTheEndsAreExact() {
        assertEquals("ff112233", blit(0xffffffff, 0xff112233))
        assertEquals("ffabcdef", blit(0xffabcdef, 0x00000000))
    }

    @Test
    fun fadingMixesWithWhatIsBeneath() {
        assertEquals("ff7f0080", blit(0xffff0000, 0xff0000ff, alpha = 128))
        assertEquals("ff7f0080", blit(0xffff0000, 0x000000ff, opaque = true, alpha = 128))
        assertEquals("ffabcdef", blit(0xffabcdef, 0xff0000ff, alpha = 0))
        assertEquals("ffabcdef", blit(0xffabcdef, 0xff0000ff, opaque = true, alpha = 0))
    }

    @Test
    fun aFadedPixelOnAnEmptyTranslucentWindowKeepsItsTransparency() {
        assertEquals("80000080", blit(0x00000000, 0xff0000ff, alpha = 128, translucent = true))
    }

    @Test
    fun aRowOfOpaquePixelsIsFadedToo() {
        val screen = IntArray(4) { 0xffffffff.toInt() }
        BlitNative.blit(screen, 4, false, IntArray(4) { 0xff000000.toInt() }, 4, 1, intArrayOf(0, 0, 4, 1), false, 64)
        assertEquals(List(4) { "ffbfbfbf" }, hex(screen))
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun build() = HostNative.load("blit.c", extra = listOf("src/test/cpp/blit_jni.c"))
    }
}

internal object BlitNative {
    @JvmStatic
    external fun blit(
        screen: IntArray,
        screenWidth: Int,
        translucent: Boolean,
        pixels: IntArray,
        width: Int,
        height: Int,
        rect: IntArray,
        opaque: Boolean,
        alpha: Int,
    )
}
