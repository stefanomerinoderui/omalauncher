package dev.omalauncher.linux

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class FexCachePresetsTest {
    private val configs =
        fexCachePresets(File("/home")).associate { it.file.path.removePrefix("/home/.fex-emu/AppConfig/") to JSONObject(String(it.content())).getJSONObject("Config") }

    @Test fun gamesAndLaunchersKeepSeparateCaches() {
        val programs = listOf("RocketLeague.exe.json", "GTA5.exe.json", "EpicGamesLauncher.json", "steamwebhelper.json", "WebKitWebProcess.x86.json", "Launcher.exe.json", "explorer.exe.json")
        val folders = programs.map { configs.getValue(it).getString("DiskCachePath") }
        assertEquals(folders.size, folders.toSet().size)
        assertEquals("/root/.cache/fex-emu/DiskCache-rocketleague/", folders.first())
    }

    @Test fun aGameMayFillMoreThanALauncher() {
        assertNotEquals(configs.getValue("EpicGamesLauncher.json").getString("DiskCacheMaxFileSize"), configs.getValue("GTA5.exe.json").getString("DiskCacheMaxFileSize"))
    }

    @Test fun aPresetLeavesTurningTheCacheOnToTheSwitch() {
        for ((program, config) in configs) assertFalse(program, config.has("DiskCache"))
    }
}
