package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class SubsurfaceOrderTest {
    private fun order(vararg children: String) = SubsurfaceOrder<String>().also { o -> children.forEach { o.add(it) } }

    @Test fun newChildrenStartAboveTheParentInOrder() {
        val o = order("a", "b")
        assertEquals(emptyList<String>(), o.below)
        assertEquals(listOf("a", "b"), o.above)
    }

    @Test fun placeBelowTheParentMovesAChildUnderIt() {
        val o = order("a", "b")
        o.placeBelow("b", null)
        assertEquals(listOf("b"), o.below)
        assertEquals(listOf("a"), o.above)
    }

    @Test fun placeAboveTheParentPutsAChildRightAboveIt() {
        val o = order("a", "b")
        o.placeAbove("b", null)
        assertEquals(listOf("b", "a"), o.above)
    }

    @Test fun placeAboveASiblingLandsRightAfterIt() {
        val o = order("a", "b", "c")
        o.placeAbove("a", "b")
        assertEquals(listOf("b", "a", "c"), o.above)
    }

    @Test fun placeBelowASiblingLandsRightBeforeIt() {
        val o = order("a", "b", "c")
        o.placeBelow("c", "b")
        assertEquals(listOf("a", "c", "b"), o.above)
    }

    @Test fun belowAChildThatIsBelowTheParentStaysBelow() {
        val o = order("a", "b")
        o.placeBelow("a", null)
        o.placeBelow("b", "a")
        assertEquals(listOf("b", "a"), o.below)
        assertEquals(emptyList<String>(), o.above)
    }

    @Test fun anUnknownSiblingChangesNothing() {
        val o = order("a", "b")
        o.placeAbove("a", "gone")
        assertEquals(listOf("a", "b"), o.above)
    }

    @Test fun removedChildrenLeaveTheOrder() {
        val o = order("a", "b")
        o.remove("a")
        assertEquals(listOf("b"), o.all)
    }
}
