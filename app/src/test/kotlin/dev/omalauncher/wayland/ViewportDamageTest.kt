package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewportDamageTest {
    private fun damage(
        surface: List<IntArray> = emptyList(),
        buffer: List<IntArray> = emptyList(),
        scale: Int = 1,
        source: SourceRect? = null,
        destination: Pair<Int, Int>? = null,
    ) = damageInBuffer(surface, buffer, 800, 600, scale, source, destination).map { it.toList() }

    @Test fun surfaceDamageIsStretchedBackToTheBuffer() {
        assertEquals(listOf(listOf(0, 0, 800, 600)), damage(surface = listOf(intArrayOf(0, 0, 400, 300)), destination = 400 to 300))
    }

    @Test fun croppedSourceOffsetsTheDamage() {
        val source = SourceRect(100f, 50f, 200f, 100f)
        assertEquals(listOf(listOf(100, 50, 100, 50)), damage(surface = listOf(intArrayOf(0, 0, 100, 50)), source = source, destination = 200 to 100))
    }

    @Test fun bufferScaleAppliesToSurfaceDamageOnly() {
        assertEquals(listOf(listOf(4, 4, 8, 8), listOf(20, 20, 20, 20)), damage(listOf(intArrayOf(10, 10, 10, 10)), listOf(intArrayOf(4, 4, 8, 8)), scale = 2))
    }

    @Test fun damageEverythingIsClipped() {
        val all = intArrayOf(0, 0, Int.MAX_VALUE, Int.MAX_VALUE)
        assertEquals(listOf(listOf(0, 0, 800, 600), listOf(0, 0, 800, 600)), damage(listOf(all), listOf(all), scale = 2))
    }

    @Test fun damageOutsideTheBufferIsDropped() {
        assertEquals(emptyList<List<Int>>(), damage(buffer = listOf(intArrayOf(900, 900, 10, 10))))
    }

    @Test fun sourceIsClippedToTheBuffer() {
        assertEquals(SourceRect(700f, 500f, 100f, 100f), SourceRect(700f, 500f, 400f, 400f).within(800, 600))
        assertNull(SourceRect(900f, 0f, 10f, 10f).within(800, 600))
    }
}
