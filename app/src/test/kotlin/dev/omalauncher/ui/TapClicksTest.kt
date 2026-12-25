package dev.omalauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TapClicksTest {
    private var now = 1000L
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val events = ArrayList<String>()
    private val window = Any()
    private val clicks =
        TapClicks(
            now = { now },
            later = { millis, action -> timers += now + millis to action },
            button = { code, pressed -> events += "${if (pressed) "press" else "release"} $code at ${now - 1000}" },
        )

    private fun runUntil(
        end: Long,
        frameEvery: Long = 0,
        drawnOn: Any = window,
    ) {
        while (now < 1000 + end) {
            now++
            timers.filter { it.first == now }.forEach { it.second() }
            if (frameEvery != 0L && (now - 1000) % frameEvery == 0L) clicks.drew(drawnOn)
        }
    }

    private fun tap(
        millis: Long,
        frameEvery: Long = 0,
    ) {
        clicks.moved(window)
        runUntil(millis, frameEvery)
        clicks.click(LEFT, drawing = frameEvery != 0L)
        runUntil(1000, frameEvery)
    }

    @Test fun aStillProgramGetsAShortClick() {
        tap(millis = 60)
        assertEquals(listOf("press 1 at 60", "release 1 at 130"), events)
    }

    @Test fun aQuickTapWaitsUntilThePointerHasArrived() {
        tap(millis = 10)
        assertEquals(listOf("press 1 at 25", "release 1 at 95"), events)
    }

    @Test fun aFastGameGetsAShortClick() {
        tap(millis = 60, frameEvery = 8)
        assertEquals(listOf("press 1 at 60", "release 1 at 130"), events)
    }

    @Test fun aSlowProgramSeesTheButtonHeldForAWholeFrame() {
        tap(millis = 50, frameEvery = 90)
        assertEquals(listOf("press 1 at 90", "release 1 at 270"), events)
    }

    @Test fun aVerySlowProgramDoesNotHoldItForever() {
        tap(millis = 50, frameEvery = 400)
        assertEquals(listOf("press 1 at 100", "release 1 at 350"), events)
    }

    @Test fun framesOfAnotherWindowDoNotCount() {
        clicks.moved(window)
        runUntil(50)
        clicks.click(LEFT, drawing = true)
        runUntil(1000, frameEvery = 10, drawnOn = Any())
        assertEquals(listOf("press 1 at 100", "release 1 at 350"), events)
    }

    @Test fun theNextTouchEndsAHeldClick() {
        clicks.moved(window)
        runUntil(100)
        clicks.click(LEFT, drawing = true)
        runUntil(140)
        clicks.moved(window)
        runUntil(1000)
        assertEquals(listOf("press 1 at 100", "release 1 at 140"), events)
    }

    @Test fun aClickCutShortBeforeThePressStillHappens() {
        clicks.moved(window)
        clicks.click(LEFT, drawing = false)
        runUntil(5)
        clicks.finish()
        runUntil(1000)
        assertEquals(listOf("press 1 at 5", "release 1 at 5"), events)
    }

    private companion object {
        const val LEFT = 1
    }
}
