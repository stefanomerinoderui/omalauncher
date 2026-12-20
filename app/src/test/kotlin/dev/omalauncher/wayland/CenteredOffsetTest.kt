package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class CenteredOffsetTest {
    @Test fun aSmallerWindowSitsInTheMiddle() {
        assertEquals(100f to 50f, centeredOffset(800f, 700f, 1000, 800))
    }

    @Test fun aWindowThatFillsTheViewHasNoOffset() {
        assertEquals(0f to 0f, centeredOffset(1000f, 800f, 1000, 800))
    }

    @Test fun aWindowThatIsTooBigIsNotShiftedOutOfView() {
        assertEquals(0f to 0f, centeredOffset(1200f, 900f, 1000, 800))
    }

    @Test fun onlyTheShortSideIsCentered() {
        assertEquals(0f to 150f, centeredOffset(1000f, 500f, 1000, 800))
    }
}
