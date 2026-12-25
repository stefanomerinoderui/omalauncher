package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowRoomTest {
    private val landscape = Size(2712, 1220)
    private val output = OutputInfo(2712, 1220, 3, 160, 72)

    @Test fun aWindowThatFitsFillsTheView() {
        assertEquals(landscape, roomFor(landscape, null))
        assertEquals(landscape, roomFor(landscape, Size(800, 600)))
    }

    @Test fun aTallMinimumGrowsTheWindowInTheViewsShape() {
        assertEquals(Size(4002, 1800), roomFor(landscape, Size(1200, 1800)))
    }

    @Test fun aViewCutShortByTheKeyboardStopsGrowing() {
        assertEquals(Size(4340, 1800), roomFor(Size(2712, 500), Size(1200, 1800)))
    }

    @Test fun theScreenGrowsOnlyWhenTheWindowIsLarger() {
        assertEquals(output, output.holding(landscape))
        assertEquals(output, output.holding(Size(2712, 600)))
        assertEquals(OutputInfo(4068, 1830, 3, 240, 108), output.holding(Size(4068, 1800)))
    }
}
