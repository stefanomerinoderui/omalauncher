package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneHeatTest {
    @Test
    fun oneValuePerLine() {
        assertEquals("throttling 2\nbattery 38.5\n", heatText(throttling = 2, batteryTenths = 385))
        assertEquals("throttling 0\nbattery -3.0\n", heatText(throttling = 0, batteryTenths = -30))
    }

    @Test
    fun noBatteryLineWithoutAReading() {
        assertEquals("throttling 0\n", heatText(throttling = 0, batteryTenths = null))
    }
}
