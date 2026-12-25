package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class AwaitedIdTest {
    @Test
    fun bothHalvesMakeOneId() {
        assertEquals(0L, awaitedId(IntArray(9)))
        assertEquals(7L, awaitedId(intArrayOf(0, 2, 1, 7, 0, 0, 0, 0, -1)))
        assertEquals(0x1_FFFF_FFFFL, awaitedId(intArrayOf(0, 2, 1, -1, 1, 0, 0, 0, -1)))
    }
}
