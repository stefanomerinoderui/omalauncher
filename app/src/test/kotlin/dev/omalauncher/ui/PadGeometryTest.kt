package dev.omalauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PadGeometryTest {
    private val cross = ButtonCross(left = "x", up = "y", right = "b", down = "a")

    @Test fun aStickFollowsTheFingerUpToItsRim() {
        assertEquals(StickPosition(0.5f, -0.25f), stickPosition(20f, -10f, 40f))
        assertEquals(StickPosition(0.6f, 0.8f), stickPosition(60f, 80f, 40f))
    }

    @Test fun aStickWithoutReachStaysCentered() {
        assertEquals(StickPosition(), stickPosition(0f, 0f, 0f))
    }

    @Test fun eachSideOfTheCrossIsItsButton() {
        assertEquals(setOf("b"), cross.at(50f, 0f, 50f))
        assertEquals(setOf("a"), cross.at(0f, 50f, 50f))
        assertEquals(setOf("x"), cross.at(-50f, 1f, 50f))
        assertEquals(setOf("x"), cross.at(-50f, -1f, 50f))
        assertEquals(setOf("y"), cross.at(0f, -50f, 50f))
    }

    @Test fun betweenTwoButtonsBothAreHeld() {
        assertEquals(setOf("b", "a"), cross.at(30f, 30f, 50f))
        assertEquals(setOf("x", "y"), cross.at(-30f, -30f, 50f))
    }

    @Test fun theCenterOfTheCrossHoldsNothing() {
        assertEquals(emptySet<String>(), cross.at(3f, -3f, 50f))
    }

    @Test fun theCrossReachesPastItsRim() {
        assertEquals(setOf("b"), cross.at(500f, 0f, 50f))
    }
}
