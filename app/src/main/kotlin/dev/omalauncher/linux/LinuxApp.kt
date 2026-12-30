package dev.omalauncher.linux

data class LinuxApp(
    val name: String,
    val exec: String,
    val terminal: Boolean,
    /** Desktop file id (foot.desktop -> "foot"); GUI apps usually use it as their Wayland app_id. */
    val id: String,
    val wmClass: String?,
    val icon: String? = null,
    val orientation: AppOrientation? = null,
    val fullscreen: Boolean = false,
    val game: Boolean = false,
    val fexCache: Boolean = false,
    val pad: Boolean = false,
    val floating: Boolean = false,
    val stats: Boolean = false,
    val shaders: Boolean = true,
    val fastX87: Boolean = false,
    val fastMemory: Boolean = false,
    val x86: Boolean = false,
    val own: Boolean = false,
)

enum class AppOrientation { LANDSCAPE, PORTRAIT }

private val STEAM_GAME = Regex("steam://rungameid/(\\d+)")

private val LinuxApp.steamWindowClass get() = STEAM_GAME.find(exec)?.let { "steam_app_${it.groupValues[1]}" }

fun LinuxApp.matches(appId: String): Boolean {
    val id = appId.lowercase()
    return this.id.lowercase() == id || wmClass?.lowercase() == id || this.id.substringAfterLast('.').lowercase() == id || steamWindowClass == id
}
