package dev.omalauncher.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchTrackerTest {
    @Test fun anAppIsOpeningFromItsLaunchUntilItHasAWindow() {
        val tracker = LaunchTracker()
        assertFalse(tracker.opening("game", hasWindow = false))
        tracker.launched("game")
        assertTrue(tracker.opening("game", hasWindow = false))
        assertFalse(tracker.opening("game", hasWindow = true))
    }

    @Test fun aWindowSeenEndsTheOpeningForGood() {
        val tracker = LaunchTracker()
        tracker.launched("game")
        tracker.windowSeen("game")
        assertFalse("after the window closes it is not opening again", tracker.opening("game", hasWindow = false))
    }

    @Test fun aTimeoutEndsTheOpening() {
        val tracker = LaunchTracker()
        val stamp = tracker.launched("game")
        tracker.expire("game", stamp)
        assertFalse(tracker.opening("game", hasWindow = false))
    }

    @Test fun anOldTimeoutDoesNotEndALaterLaunch() {
        val tracker = LaunchTracker()
        val first = tracker.launched("game")
        tracker.launched("game")
        tracker.expire("game", first)
        assertTrue(tracker.opening("game", hasWindow = false))
    }

    @Test fun otherAppsAreUnaffected() {
        val tracker = LaunchTracker()
        tracker.launched("game")
        assertFalse(tracker.opening("editor", hasWindow = false))
    }
}
