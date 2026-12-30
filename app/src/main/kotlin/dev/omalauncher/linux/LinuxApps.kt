package dev.omalauncher.linux

import java.io.File
import java.nio.file.Files

internal fun List<LinuxApp>.ofWindow(
    appId: String,
    lastLaunch: (id: String) -> Long,
): LinuxApp? = filter { it.matches(appId) }.maxWithOrNull(compareBy({ lastLaunch(it.id) }, { it.own }, { !it.x86 }))

private val FIELD_CODE = Regex("%[fFuUdDnNickvm]")

/** A user entry replaces the system one with the same file name (XDG), so a NoDisplay=true file in ~/.local/share/applications hides a package's entry. */
fun loadLinuxApps(
    rootfs: File,
    applications: File,
    x86Root: File? = null,
): List<LinuxApp> {
    val guestFs = GuestFs(hostOf = { path -> File(rootfs, path.removePrefix("/")) })
    val files =
        listOf(applications, File(rootfs, "usr/share/applications"))
            .flatMap { it.listFiles { f -> f.extension == "desktop" }.orEmpty().toList() }
            .distinctBy { it.name }
    val entries =
        files.mapNotNull { file ->
            runCatching {
                val source = if (file.isFile) file else guestFs.host("/" + file.relativeTo(rootfs).invariantSeparatorsPath)
                parseDesktopEntry(source, file.nameWithoutExtension)?.copy(own = file.parentFile == applications)
            }.getOrNull()
        }
    val native = withCliApps(entries, files.mapTo(HashSet()) { it.nameWithoutExtension }, rootfs)
    return (native + x86Apps(rootfs, x86Root, files.mapTo(HashSet()) { it.name }))
        .distinctBy { it.name }
        .sortedBy { it.name.lowercase() }
}

private fun x86Apps(
    rootfs: File,
    x86Root: File?,
    taken: Set<String>,
): List<LinuxApp> =
    File(x86Root ?: return emptyList(), "usr/share/applications")
        .listFiles { f -> f.extension == "desktop" && f.name !in taken }
        .orEmpty()
        .sortedBy { it.name }
        .mapNotNull { runCatching { parseDesktopEntry(it) }.getOrNull() }
        .map { it.copy(exec = x86Exec(rootfs, it.exec), x86 = true) }

private val ENV_ASSIGNMENT = Regex("[A-Za-z_][A-Za-z0-9_]*=.*")

private fun x86Exec(
    rootfs: File,
    exec: String,
): String {
    val tokens = exec.split(' ').filter { it.isNotEmpty() }
    val index = tokens.indexOfFirst { it.substringAfterLast('/') != "env" && !ENV_ASSIGNMENT.matches(it) }
    val program = tokens.getOrNull(index)?.trim('"')?.substringAfterLast('/')
    val link = File(rootfs, "${Fex.LINKS.removePrefix("/")}/bin/$program").toPath()
    return when (runCatching { Files.readSymbolicLink(link).fileName.toString() }.getOrNull()) {
        "run-webkit" -> "fexwebkit env $exec"
        "run-steam" -> (listOf("fexsteam") + tokens.drop(index + 1)).joinToString(" ")
        else -> "FEX /usr/bin/env $exec"
    }
}

fun autostartCommands(directory: File): List<String> =
    directory
        .listFiles { f -> f.extension == "desktop" }
        .orEmpty()
        .sortedBy { it.name }
        .mapNotNull { runCatching { autostartCommand(readDesktopFields(it)) }.getOrNull() }

private fun autostartCommand(fields: Map<String, String>): String? {
    if (fields["Type"] != "Application" || fields["Hidden"] == "true" || fields["X-GNOME-Autostart-enabled"] == "false") return null
    return fields["Exec"]?.replace(FIELD_CODE, "")?.trim()?.takeIf { it.isNotEmpty() }
}

private fun readDesktopFields(file: File): Map<String, String> {
    var inEntry = false
    val fields = mutableMapOf<String, String>()
    file.forEachLine { raw ->
        val line = raw.trim()
        if (line.startsWith("[")) {
            inEntry = line == "[Desktop Entry]"
        } else if (inEntry && '=' in line) {
            val key = line.substringBefore('=')
            fields.putIfAbsent(key, line.substringAfter('='))
        }
    }
    return fields
}

internal fun parseDesktopEntry(
    file: File,
    id: String = file.nameWithoutExtension,
): LinuxApp? {
    val fields = readDesktopFields(file)
    if (fields["Type"] != "Application") return null
    if (fields["NoDisplay"] == "true" || fields["Hidden"] == "true") return null
    val name = fields["Name"] ?: return null
    val exec = fields["Exec"]?.replace(FIELD_CODE, "")?.trim() ?: return null
    return LinuxApp(
        name,
        exec,
        fields["Terminal"] == "true",
        id,
        fields["StartupWMClass"],
        fields["Icon"],
        orientation = AppOrientation.entries.firstOrNull { it.name.equals(fields["X-Omalauncher-Orientation"], ignoreCase = true) },
        fullscreen = fields["X-Omalauncher-Fullscreen"] == "true",
        game = fields["X-Omalauncher-Game"] == "true",
        fexCache = fields["X-Omalauncher-FexCache"] == "true",
        pad = fields["X-Omalauncher-Pad"] == "true",
        floating = fields["X-Omalauncher-Float"] == "true",
        stats = fields["X-Omalauncher-Stats"] == "true",
        shaders = fields["X-Omalauncher-Shaders"] != "false",
        fastX87 = fields["X-Omalauncher-FastX87"] == "true",
        fastMemory = fields["X-Omalauncher-FastMemory"] == "true",
    )
}

private val ICON_SIZES = listOf("256x256", "192x192", "128x128", "96x96", "72x72", "64x64", "48x48")

private const val SMALL_ICON_SIZE = "32x32"

fun resolveLinuxIcon(
    rootfs: File,
    icon: String,
): File? {
    if (icon.startsWith("/")) return File(rootfs, icon.removePrefix("/")).takeIf { it.isFile && it.extension in ICON_TYPES }
    val candidates =
        ICON_SIZES.map { "usr/share/icons/hicolor/$it/apps/$icon.png" } +
            "usr/share/pixmaps/$icon.png" +
            ICON_SIZES.map { "root/.local/share/icons/hicolor/$it/apps/$icon.png" } +
            "usr/share/icons/hicolor/scalable/apps/$icon.svg" +
            "usr/share/pixmaps/$icon.svg" +
            "root/.local/share/icons/hicolor/scalable/apps/$icon.svg" +
            "usr/share/icons/hicolor/$SMALL_ICON_SIZE/apps/$icon.png" +
            "root/.local/share/icons/hicolor/$SMALL_ICON_SIZE/apps/$icon.png"
    return candidates.map { File(rootfs, it) }.firstOrNull { it.isFile }
}

private val ICON_TYPES = setOf("png", "svg")
