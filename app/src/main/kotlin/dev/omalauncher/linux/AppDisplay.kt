package dev.omalauncher.linux

import dev.omalauncher.upgrade.Versioned
import dev.omalauncher.upgrade.mapEntries
import org.json.JSONObject
import java.io.File

data class AppDisplay(
    val orientation: AppOrientation?,
    val fullscreen: Boolean,
) {
    fun with(setting: String): AppDisplay? =
        when (setting) {
            LANDSCAPE -> copy(orientation = AppOrientation.LANDSCAPE)
            PORTRAIT -> copy(orientation = AppOrientation.PORTRAIT)
            AUTO, AUTOROTATE -> copy(orientation = null)
            FULLSCREEN -> copy(fullscreen = true)
            WINDOWED -> copy(fullscreen = false)
            else -> null
        }

    val orientationWord: String get() = orientation?.name?.lowercase() ?: AUTO

    fun offers(): List<String> =
        listOf(LANDSCAPE, PORTRAIT, AUTOROTATE).filter { with(it) != this } + if (fullscreen) WINDOWED else FULLSCREEN

    companion object {
        const val LANDSCAPE = "landscape"
        const val PORTRAIT = "portrait"
        const val AUTO = "auto"
        const val AUTOROTATE = "autorotate"
        const val FULLSCREEN = "fullscreen"
        const val WINDOWED = "windowed"
        val WORDS = listOf(LANDSCAPE, PORTRAIT, AUTOROTATE, FULLSCREEN, WINDOWED)
        val SETTINGS = listOf(LANDSCAPE, PORTRAIT, AUTO, FULLSCREEN, WINDOWED)
    }
}

class AppDisplayStore(
    private val file: File,
) {
    fun read(): Map<String, AppDisplay> =
        Versioned.readFile(file, VERSION)?.mapEntries { _, o ->
            AppDisplay(AppOrientation.entries.firstOrNull { it.name.equals(o.optString("orientation"), ignoreCase = true) }, o.optBoolean("fullscreen"))
        } ?: emptyMap()

    fun write(all: Map<String, AppDisplay>) {
        val data = JSONObject()
        for ((id, d) in all) data.put(id, JSONObject().put("orientation", d.orientationWord).put("fullscreen", d.fullscreen))
        Versioned.writeFile(file, VERSION, data)
    }

    private companion object {
        const val VERSION = 1
    }
}
