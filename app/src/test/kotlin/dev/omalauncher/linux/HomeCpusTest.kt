package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeCpusTest {
    private fun first(
        count: Int,
        vararg capacities: Int,
    ) = HomeCpus(capacities.toList()).let { cpus -> List(count) { cpus.next() } }

    @Test
    fun eachProotGetsTheNextFastCpu() {
        assertEquals(listOf(6, 5, 4, 6), first(4, 300, 300, 300, 300, 900, 900, 900, 1024))
        assertEquals(listOf(7, 6, 7), first(3, 300, 300, 300, 300, 300, 300, 1024, 1024))
    }

    @Test
    fun aSmallPhoneUsesItsOnlyFastCpu() {
        assertEquals(listOf(2, 2), first(2, 300, 300, 1024))
    }

    @Test
    fun prootChoosesWhereTheKernelTellsNoCapacities() {
        assertNull(first(1, 0, 0, 0, 0).single())
    }
}
