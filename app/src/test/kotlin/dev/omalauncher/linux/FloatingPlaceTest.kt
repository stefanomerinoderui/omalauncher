package dev.omalauncher.linux

import dev.omalauncher.wayland.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingPlaceTest {
    private val screen = Size(1000, 2000)

    @Test fun aWindowOpensCenteredAtItsOwnSizeUnderACaption() {
        assertEquals(Place(200, 650, 600, 700), floatingPlace(Size(600, 600), screen, 100))
    }

    @Test fun aLargeWindowLeavesSomeOfTheScreenFree() {
        assertEquals(Place(50, 100, 900, 1800), floatingPlace(Size(4000, 3000), screen, 100))
    }

    @Test fun aTinyWindowCanStillBeGrabbed() {
        assertEquals(Place(400, 800, 200, 400), floatingPlace(Size(1, 1), screen, 100))
    }
}
