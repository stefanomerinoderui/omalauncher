package dev.omalauncher.linux

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.omalauncher.graphics.PixelIcons
import dev.omalauncher.linux.LinuxApp
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.loadLinuxApps
import dev.omalauncher.graphics.bitmapMask
import dev.omalauncher.graphics.decodeIcon
import dev.omalauncher.graphics.pixelTile
import dev.omalauncher.theme.LauncherStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LinuxAppCatalog(
    private val context: Context,
    private val proot: Proot,
) {
    val apps = mutableStateListOf<LinuxApp>()

    private val displayStore = AppDisplayStore(File(context.filesDir, "linux-app-display.json"))

    private val displays = mutableStateMapOf<String, AppDisplay>().also { it.putAll(displayStore.read()) }

    val hud = HudConfig(proot.rootfs)

    fun displayOf(app: LinuxApp): AppDisplay = displays[app.id] ?: AppDisplay(app.orientation, app.fullscreen, app.game)

    fun fexCacheOf(app: LinuxApp): Boolean = displayOf(app).fexCache ?: app.fexCache

    fun padOf(app: LinuxApp): Boolean = displayOf(app).pad ?: app.pad

    fun floatingOf(app: LinuxApp): Boolean = displayOf(app).floating ?: app.floating

    fun statsOf(app: LinuxApp): Boolean = displayOf(app).stats ?: app.stats

    fun shadersOf(app: LinuxApp): Boolean = displayOf(app).shaders ?: app.shaders

    fun fastX87Of(app: LinuxApp): Boolean = displayOf(app).fastX87 ?: app.fastX87

    fun fastMemoryOf(app: LinuxApp): Boolean = displayOf(app).fastMemory ?: app.fastMemory

    fun setDisplay(
        app: LinuxApp,
        display: AppDisplay,
    ) {
        displays[app.id] = display
        runCatching { displayStore.write(displays.toMap()) }
        hud.update(app.id, display.stats != false, display.hudTextSize)
    }

    val icons = mutableStateMapOf<String, ImageBitmap>()

    val masks = mutableStateMapOf<String, ImageBitmap>()

    private val pixelTiles = mutableStateMapOf<String, Pair<ImageBitmap, ImageBitmap>>()

    fun icon(
        id: String,
        mono: Boolean,
    ): ImageBitmap? {
        pixelTiles[id]?.takeIf { LauncherStyle.pixelIcons }?.let { (icon, mask) -> return if (mono) mask else icon }
        return if (mono) masks[id] else icons[id]
    }

    var removals by mutableStateOf(emptyMap<String, AppRemoval>())
        private set

    private val appRemovals = AppRemovals(proot.rootfs, proot.applications)

    private val iconFiles = HashMap<String, File>()

    var listed by mutableStateOf(false)

    private val refreshing = Mutex()

    private var x86Root: File? = null

    suspend fun find(query: String): LinuxApp? {
        apps.named(query)?.let { return it }
        refresh()
        return apps.named(query)
    }

    suspend fun refresh() = refreshing.withLock { rescan() }

    private suspend fun rescan() {
        val (loaded, removable) =
            withContext(Dispatchers.IO) {
                x86Root = x86Rootfs(proot.rootfs)
                val found = loadLinuxApps(proot.rootfs, proot.applications, x86Root)
                found to appRemovals.of(found)
            }
        removals = removable
        if (loaded != apps.toList()) {
            apps.clear()
            apps += loaded
        }
        listed = true
        val ids = loaded.mapTo(HashSet()) { it.id }
        val files = withContext(Dispatchers.IO) { loaded.mapNotNull { app -> iconOf(app)?.let { app.id to it } }.toMap() }
        for (id in iconFiles.filter { (id, file) -> files[id] != file }.keys) {
            icons -= id
            masks -= id
            iconFiles -= id
        }
        icons.keys.retainAll(ids)
        masks.keys.retainAll(ids)
        val size = (52 * context.resources.displayMetrics.density).toInt()
        pixelTiles.keys.retainAll(ids)
        for (app in loaded) {
            val name = PIXEL_TILES[app.icon] ?: continue
            if (app.id !in pixelTiles) pixelTiles[app.id] = withContext(Dispatchers.IO) { pixelTile(name, size) }
        }
        for ((id, file) in files) {
            if (id in icons) continue
            val (icon, mask) =
                withContext(Dispatchers.IO) {
                    decodeIcon(file, size)?.let { it.asImageBitmap() to bitmapMask(it).asImageBitmap() }
                } ?: continue
            icons[id] = icon
            masks[id] = mask
            iconFiles[id] = file
        }
    }

    private fun iconOf(app: LinuxApp): File? = x86Root?.takeIf { app.x86 }?.let { iconFile(it, app) } ?: iconFile(proot.rootfs, app)

    private fun pixelTile(
        name: String,
        size: Int,
    ): Pair<ImageBitmap, ImageBitmap> {
        val tile = pixelTile(requireNotNull(PixelIcons.named(context, name)) { "pixel-icons.txt has no $name" }, size, TILE_PLATE, TILE_COLORS)
        return tile.asImageBitmap() to bitmapMask(tile).asImageBitmap()
    }

    fun clear() {
        pixelTiles.clear()
        apps.clear()
        removals = emptyMap()
        icons.clear()
        masks.clear()
        iconFiles.clear()
    }
}

private val PIXEL_TILES = listOf("files", "editor", "voice", "omaterminal").associate { bundledIcon(it) to "app-$it" }

private const val TILE_PLATE = 0xFF1A1B26.toInt()

private val TILE_COLORS = mapOf('m' to 0xFF7AA2F7.toInt(), 'k' to 0xFFBB9AF7.toInt())
