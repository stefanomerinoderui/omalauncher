package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class AppDisplayTest {
    private val auto = AppDisplay(null, false)

    @Test fun anAppThatFollowsThePhoneOffersBothLocksAndFullscreen() {
        assertEquals(listOf("landscape", "portrait", "fullscreen", "game"), auto.offers())
    }

    @Test fun aLockedAppOffersTheOtherLockAndUnlocking() {
        assertEquals(listOf("portrait", "autorotate", "fullscreen", "game"), AppDisplay(AppOrientation.LANDSCAPE, false).offers())
        assertEquals(listOf("landscape", "autorotate", "windowed", "normal"), AppDisplay(AppOrientation.PORTRAIT, true, game = true).offers())
    }

    @Test fun everyOfferedWordChangesTheDisplay() {
        val shown = AppDisplay(AppOrientation.LANDSCAPE, true)
        for (word in shown.offers()) assertEquals(word, false, shown.with(word) == shown)
    }

    @Test fun aSettingChangesOnlyItsOwnField() {
        assertEquals(AppDisplay(AppOrientation.PORTRAIT, true), AppDisplay(null, true).with("portrait"))
        assertEquals(AppDisplay(null, false), AppDisplay(AppOrientation.LANDSCAPE, false).with("auto"))
        assertEquals(AppDisplay(null, true), auto.with("fullscreen"))
    }

    @Test fun theFexCacheFollowsTheDesktopFileUntilItIsChosen() {
        assertNull(auto.fexCache)
        assertEquals(true, auto.with("fastx87")?.fastX87)
        assertEquals(false, auto.with("nofastx87")?.fastX87)
        assertEquals(true, auto.with("fastmemory")?.fastMemory)
        assertEquals(false, auto.with("nofastmemory")?.fastMemory)
        assertEquals(true, auto.with("fexcache")?.fexCache)
        assertEquals(false, auto.with("nofexcache")?.fexCache)
    }

    @Test fun theControllerFollowsTheDesktopFileUntilItIsChosen() {
        assertNull(auto.pad)
        assertEquals(true, auto.with("pad")?.pad)
        assertEquals(false, auto.with("nopad")?.pad)
    }

    @Test fun theNumbersFollowTheDesktopFileUntilTheyAreChosen() {
        assertNull(auto.stats)
        assertEquals(true, auto.with("stats")?.stats)
        assertEquals(false, auto.with("nostats")?.stats)
        assertNull(auto.shaders)
        assertEquals(true, auto.with("shaders")?.shaders)
        assertEquals(false, auto.with("noshaders")?.shaders)
    }

    @Test fun anUnknownSettingChangesNothing() {
        assertNull(auto.with("sideways"))
    }

    @Test fun theStoreKeepsWhatWasSetPerApp() {
        val file = Files.createTempDirectory("display").resolve("linux-app-display.json").toFile()
        val store = AppDisplayStore(file)
        val saved =
            mapOf(
                "rocket-league" to AppDisplay(AppOrientation.LANDSCAPE, true, game = true, stretch = true),
                "foot" to auto,
                "epic" to auto.copy(fexCache = true),
                "vkcube" to auto.copy(fexCache = false),
                "supertux" to auto.copy(pad = true),
                "gimp" to auto.copy(floating = true),
                "vkcubepp" to auto.copy(stats = true, shaders = false),
                "quakelive" to auto.copy(fastX87 = true, fastMemory = false, shaders = true),
            )
        store.write(saved)
        assertEquals(saved, AppDisplayStore(file).read())
    }

    @Test fun anOldStoreWithoutShadersReadsNull() {
        val file = Files.createTempDirectory("display").resolve("linux-app-display.json").toFile()
        file.writeText("""{"v":1,"data":{"game":{"orientation":"landscape","fullscreen":true,"game":true,"stretch":false,"stats":true}}}""")
        val read = AppDisplayStore(file).read().getValue("game")
        assertEquals(AppOrientation.LANDSCAPE, read.orientation)
        assertEquals(true, read.stats)
        assertNull(read.shaders)
    }

    @Test fun fexSpeedSwitchesstayOffByDefaultAndSetTheirVariablesWhenChosen() {
        val plain = LinuxApp("Game", "game", terminal = false, id = "game", wmClass = null)
        assertEquals(emptyList<String>(), fexOptionsEnv(auto, plain, fexInstalled = true))
        assertEquals(
            listOf("FEX_X87REDUCEDPRECISION=1", "FEX_TSOENABLED=0"),
            fexOptionsEnv(auto.copy(fastX87 = true, fastMemory = true), plain, fexInstalled = true),
        )
        assertEquals(
            listOf("FEX_TSOENABLED=1"),
            fexOptionsEnv(auto.copy(fastX87 = false, fastMemory = false), plain, fexInstalled = true),
        )
        assertEquals(
            "off keeps the default of what runs the program, which is fast on ARM64 Proton",
            emptyList<String>(),
            fexOptionsEnv(auto.copy(fastX87 = false), plain.copy(fastX87 = true), fexInstalled = true),
        )
        assertEquals(
            emptyList<String>(),
            fexOptionsEnv(auto.copy(fastX87 = true, fastMemory = true), plain, fexInstalled = false),
        )
    }

    @Test fun aMissingStoreReadsEmpty() {
        assertEquals(emptyMap<String, AppDisplay>(), AppDisplayStore(Files.createTempDirectory("display").resolve("none.json").toFile()).read())
    }
}
