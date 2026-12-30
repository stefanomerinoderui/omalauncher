package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BgraFramesTest {
    @Test
    fun onlyBgraFormatsAreBgra() {
        for (format in listOf(44, 50)) assertTrue(isBgra(format))
        for (format in listOf(37, 43)) assertFalse(isBgra(format))
    }

    @Test
    fun onByDefaultExceptOnAndroid16() {
        for (sdk in listOf(29, 35, 37)) assertTrue(bgraAllowed(wanted = true, checkedBuild = null, build = "a", sdk = sdk))
        assertFalse(bgraAllowed(wanted = true, checkedBuild = null, build = "a", sdk = 36))
    }

    @Test
    fun android16KeepsItOnOnlyForTheBuildThatPassedTheCheck() {
        assertTrue(bgraAllowed(wanted = true, checkedBuild = "a", build = "a", sdk = 36))
        assertFalse(bgraAllowed(wanted = true, checkedBuild = "a", build = "b", sdk = 36))
    }

    @Test
    fun offStaysOff() {
        for (sdk in listOf(35, 36, 37)) assertFalse(bgraAllowed(wanted = false, checkedBuild = "a", build = "a", sdk = sdk))
    }

    @Test
    fun theCheckNeedsTheRightColor() {
        assertEquals(BgraCheck.Works, bgraVerdict(0xFFF08010.toInt()))
        assertEquals(BgraCheck.Works, bgraVerdict(0xFFEE8211.toInt()))
        assertEquals(BgraCheck.Broken, bgraVerdict(0))
        assertEquals(BgraCheck.Broken, bgraVerdict(0xFF1080F0.toInt()))
    }

    @Test
    fun appsDrawWithOpenGlUnlessAndroidSaysVulkan() {
        assertTrue(appsDrawWithOpenGl("skiagl", "true"))
        assertTrue(appsDrawWithOpenGl("", ""))
        assertFalse(appsDrawWithOpenGl("", "true"))
        assertFalse(appsDrawWithOpenGl("skiavk", ""))
    }
}
