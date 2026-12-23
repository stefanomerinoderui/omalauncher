package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class HungWindowsTest {
    private class Window(
        val answers: Boolean = true,
        val supportsPing: Boolean = true,
    ) : Pingable {
        override var awaitingPong = false
        var pings = 0

        override fun ping() {
            pings++
            awaitingPong = supportsPing && !answers
        }
    }

    private val events = ArrayList<String>()
    private val hung = HungWindows<Window>({ events += "hung" }, { events += "recovered" })

    private fun check(
        times: Int,
        vararg windows: Window,
        showing: Boolean = true,
    ) = repeat(times) { hung.check(windows.toList()) { showing } }

    @Test fun aSilentWindowIsReportedOnce() {
        val window = Window(answers = false)
        check(HungWindows.LIMIT, window)
        assertEquals(emptyList<String>(), events)
        check(5, window)
        assertEquals(listOf("hung"), events)
        assertEquals(1, window.pings)
    }

    @Test fun windowsThatAnswerOrCannotBePingedAreFine() {
        check(20, Window(), Window(answers = false, supportsPing = false))
        assertEquals(emptyList<String>(), events)
    }

    @Test fun aLateAnswerWithdrawsTheReport() {
        val window = Window(answers = false)
        check(HungWindows.LIMIT + 1, window)
        window.awaitingPong = false
        check(1, window)
        assertEquals(listOf("hung", "recovered"), events)
    }

    @Test fun closingAHungWindowWithdrawsTheReport() {
        check(HungWindows.LIMIT + 1, Window(answers = false))
        check(1)
        assertEquals(listOf("hung", "recovered"), events)
    }

    @Test fun aHiddenWindowIsNeitherPingedNorCounted() {
        val window = Window(answers = false)
        check(20, window, showing = false)
        assertEquals(0, window.pings)
        check(3, window)
        check(20, window, showing = false)
        assertEquals(emptyList<String>(), events)
    }
}
