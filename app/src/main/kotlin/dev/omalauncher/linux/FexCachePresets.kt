package dev.omalauncher.linux

import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.File

private const val LAUNCHER_BYTES = 1L shl 30
private const val GAME_BYTES = 4L shl 30

private class FexCachePreset(
    val folder: String,
    val maxBytes: Long,
    val programs: List<String>,
)

private val PRESETS =
    listOf(
        FexCachePreset("epic", LAUNCHER_BYTES, listOf("EpicGamesLauncher")),
        FexCachePreset("steam", LAUNCHER_BYTES, listOf("steam", "steamservice", "steamwebhelper")),
        FexCachePreset("webkit", LAUNCHER_BYTES, listOf("WebKitNetworkProcess", "WebKitNetworkProcess.x86", "WebKitWebProcess", "WebKitWebProcess.x86")),
        FexCachePreset(
            "wine",
            LAUNCHER_BYTES,
            listOf("cmd", "conhost", "explorer", "lsass", "plugplay", "rpcss", "services", "svchost", "tabtip", "wineboot", "winedevice").map { "$it.exe" } + "wineserver.real",
        ),
        FexCachePreset(
            "rockstar",
            GAME_BYTES,
            listOf("Launcher", "LauncherPatcher", "PlayGTAV", "RockstarErrorHandler", "RockstarService", "RockstarSteamHelper", "SocialClubHelper").map { "$it.exe" },
        ),
        FexCachePreset("rocketleague", GAME_BYTES, listOf("RocketLeague.exe")),
        FexCachePreset("gta5", GAME_BYTES, listOf("GTA5.exe")),
    )

internal fun fexCachePresets(home: File): List<Managed> =
    PRESETS.flatMap { preset ->
        preset.programs.map { program ->
            Managed.text(File(home, ".fex-emu/AppConfig/$program.json"), Policy.Seeded) { config(preset) }
        }
    }

private fun config(preset: FexCachePreset) =
    """
    {
      "Config": {
        "DiskCachePath": "${Proot.GUEST_HOME}/.cache/fex-emu/DiskCache-${preset.folder}/",
        "DiskCacheMaxFileSize": "${preset.maxBytes}"
      }
    }

    """.trimIndent()
