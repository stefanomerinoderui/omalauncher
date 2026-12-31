package dev.omalauncher.linux

import java.io.File

private val SHORTCUT = Regex("steam://rungameid/(\\d+)")
private val WINDOW_CLASS = Regex("steam_app_[1-9]\\d*", RegexOption.IGNORE_CASE)
private const val GAME_NUMBER = "SteamAppId="

internal val LinuxApp.steamWindowClass get() = SHORTCUT.find(exec)?.let { windowClass(it.groupValues[1]) }

internal fun isSteamGameWindow(appId: String) = WINDOW_CLASS.matches(appId)

internal fun steamGameWindowOf(
    pid: Int,
    procRoot: File = File("/proc"),
): String? {
    if (pid <= 0) return null
    val environment = runCatching { File(procRoot, "$pid/environ").readText() }.getOrNull() ?: return null
    val number = environment.split('\u0000').firstOrNull { it.startsWith(GAME_NUMBER) }?.removePrefix(GAME_NUMBER) ?: return null
    return windowClass(number).takeIf(::isSteamGameWindow)
}

private fun windowClass(number: String) = "steam_app_$number"
