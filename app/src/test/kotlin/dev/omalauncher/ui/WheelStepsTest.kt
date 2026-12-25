package dev.omalauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WheelStepsTest {
    private val wheel = WheelSteps()

    private fun turn(vararg notches: Float) = notches.map(wheel::add)

    @Test fun wholeNotchesPassThrough() = assertEquals(listOf(1, -1, 3), turn(1f, -1f, 3f))

    @Test fun fractionsAddUpToANotch() = assertEquals(listOf(0, 0, 0, 1, 0, 0, 0, 1), turn(.25f, .25f, .25f, .25f, .25f, .25f, .25f, .25f))

    @Test fun roundingLosesNoNotch() = assertEquals(4, turn(*FloatArray(28) { 1f / 7 }).sum())

    @Test fun moreThanANotchKeepsTheRest() = assertEquals(listOf(1, 2), turn(1.5f, 1.5f))

    @Test fun turningBackStartsOver() = assertEquals(listOf(0, 0, -1), turn(.75f, -.5f, -.5f))

    @Test fun theOtherAxisDoesNotResetIt() = assertEquals(listOf(0, 0, 1), turn(.5f, 0f, .5f))
}
