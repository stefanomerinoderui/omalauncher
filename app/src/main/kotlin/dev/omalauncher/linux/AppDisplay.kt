package dev.omalauncher.linux

import dev.omalauncher.upgrade.Versioned
import dev.omalauncher.upgrade.mapEntries
import org.json.JSONObject
import java.io.File

data class AppDisplay(
    val orientation: AppOrientation?,
    val fullscreen: Boolean,
    val game: Boolean = false,
    val stretch: Boolean = false,
    val fexCache: Boolean? = null,
    val pad: Boolean? = null,
    val floating: Boolean? = null,
    val stats: Boolean? = null,
    val fastX87: Boolean? = null,
    val fastMemory: Boolean? = null,
    val hudTextSize: Int? = null,
    val shaders: Boolean? = null,
) {
    fun with(setting: String): AppDisplay? =
        when (setting) {
            LANDSCAPE -> copy(orientation = AppOrientation.LANDSCAPE)
            PORTRAIT -> copy(orientation = AppOrientation.PORTRAIT)
            AUTO, AUTOROTATE -> copy(orientation = null)
            FULLSCREEN -> copy(fullscreen = true)
            WINDOWED -> copy(fullscreen = false)
            GAME -> copy(game = true)
            NORMAL -> copy(game = false)
            FEX_CACHE -> copy(fexCache = true)
            NO_FEX_CACHE -> copy(fexCache = false)
            PAD -> copy(pad = true)
            NO_PAD -> copy(pad = false)
            FLOAT -> copy(floating = true)
            NO_FLOAT -> copy(floating = false)
            STATS -> copy(stats = true)
            NO_STATS -> copy(stats = false)
            SHADERS -> copy(shaders = true)
            NO_SHADERS -> copy(shaders = false)
            FASTX87 -> copy(fastX87 = true)
            NO_FASTX87 -> copy(fastX87 = false)
            FASTMEMORY -> copy(fastMemory = true)
            NO_FASTMEMORY -> copy(fastMemory = false)
            else -> null
        }

    val orientationWord: String get() = orientation?.name?.lowercase() ?: AUTO

    fun offers(): List<String> =
        listOf(LANDSCAPE, PORTRAIT, AUTOROTATE).filter { with(it) != this } + listOf(if (fullscreen) WINDOWED else FULLSCREEN, if (game) NORMAL else GAME)

    companion object {
        const val LANDSCAPE = "landscape"
        const val PORTRAIT = "portrait"
        const val AUTO = "auto"
        const val AUTOROTATE = "autorotate"
        const val FULLSCREEN = "fullscreen"
        const val WINDOWED = "windowed"
        const val GAME = "game"
        const val NORMAL = "normal"
        const val FEX_CACHE = "fexcache"
        const val NO_FEX_CACHE = "nofexcache"
        const val PAD = "pad"
        const val NO_PAD = "nopad"
        const val FLOAT = "float"
        const val NO_FLOAT = "nofloat"
        const val STATS = "stats"
        const val NO_STATS = "nostats"
        const val SHADERS = "shaders"
        const val NO_SHADERS = "noshaders"
        const val FASTX87 = "fastx87"
        const val NO_FASTX87 = "nofastx87"
        const val FASTMEMORY = "fastmemory"
        const val NO_FASTMEMORY = "nofastmemory"
        val WORDS = listOf(LANDSCAPE, PORTRAIT, AUTOROTATE, FULLSCREEN, WINDOWED, GAME, NORMAL)
        val SETTINGS = listOf(LANDSCAPE, PORTRAIT, AUTO, FULLSCREEN, WINDOWED, GAME, NORMAL, FEX_CACHE, NO_FEX_CACHE, PAD, NO_PAD, FLOAT, NO_FLOAT, STATS, NO_STATS, SHADERS, NO_SHADERS, FASTX87, NO_FASTX87, FASTMEMORY, NO_FASTMEMORY)
    }
}

internal fun fexOptionsEnv(
    display: AppDisplay,
    app: LinuxApp,
    fexInstalled: Boolean,
): List<String> {
    if (!fexInstalled) return emptyList()
    return buildList {
        val cache = display.fexCache ?: app.fexCache.takeIf { it }
        if (cache != null) add("FEX_DISKCACHE=${if (cache) 1 else 0}")
        val fastX87 = display.fastX87 ?: app.fastX87.takeIf { it }
        if (fastX87 != null) add("FEX_X87REDUCEDPRECISION=${if (fastX87) 1 else 0}")
        val fastMemory = display.fastMemory ?: app.fastMemory.takeIf { it }
        if (fastMemory != null) add("FEX_TSOENABLED=${if (fastMemory) 0 else 1}")
    }
}

class AppDisplayStore(
    private val file: File,
) {
    fun read(): Map<String, AppDisplay> =
        Versioned.readFile(file, VERSION)?.mapEntries { _, o ->
            AppDisplay(AppOrientation.entries.firstOrNull { it.name.equals(o.optString("orientation"), ignoreCase = true) }, o.optBoolean("fullscreen"), o.optBoolean("game"), o.optBoolean("stretch"), o.switch("fexCache"), o.switch("pad"), o.switch("floating"), o.switch("stats"), o.switch("fastX87"), o.switch("fastMemory"), if (o.has("hudTextSize")) o.optInt("hudTextSize") else null, o.switch("shaders"))
        } ?: emptyMap()

    private fun JSONObject.switch(name: String): Boolean? = if (has(name)) optBoolean(name) else null

    fun write(all: Map<String, AppDisplay>) {
        val data = JSONObject()
        for ((id, d) in all) data.put(id, JSONObject().put("orientation", d.orientationWord).put("fullscreen", d.fullscreen).put("game", d.game).put("stretch", d.stretch).putOpt("fexCache", d.fexCache).putOpt("pad", d.pad).putOpt("floating", d.floating).putOpt("stats", d.stats).putOpt("fastX87", d.fastX87).putOpt("fastMemory", d.fastMemory).putOpt("hudTextSize", d.hudTextSize).putOpt("shaders", d.shaders))
        Versioned.writeFile(file, VERSION, data)
    }

    private companion object {
        const val VERSION = 1
    }
}
