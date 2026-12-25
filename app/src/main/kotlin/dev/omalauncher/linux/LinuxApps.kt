package dev.omalauncher.linux

import java.io.File

private val FIELD_CODE = Regex("%[fFuUdDnNickvm]")

/** A user entry replaces the system one with the same file name (XDG), so a NoDisplay=true file in ~/.local/share/applications hides a package's entry. */
fun loadLinuxApps(
    rootfs: File,
    applications: File,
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
                parseDesktopEntry(source, file.nameWithoutExtension)
            }.getOrNull()
        }
    return withCliApps(entries, files.mapTo(HashSet()) { it.nameWithoutExtension }, rootfs)
        .distinctBy { it.name }
        .sortedBy { it.name.lowercase() }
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
    )
}

private val ICON_SIZES = listOf("256x256", "192x192", "128x128", "96x96", "72x72", "64x64", "48x48")

fun resolveLinuxIcon(
    rootfs: File,
    icon: String,
): File? {
    if (icon.startsWith("/")) return File(rootfs, icon.removePrefix("/")).takeIf { it.isFile && it.extension in ICON_TYPES }
    val candidates =
        ICON_SIZES.map { "usr/share/icons/hicolor/$it/apps/$icon.png" } +
            "usr/share/pixmaps/$icon.png" +
            "root/.local/share/icons/hicolor/256x256/apps/$icon.png" +
            "usr/share/icons/hicolor/scalable/apps/$icon.svg" +
            "usr/share/pixmaps/$icon.svg" +
            "root/.local/share/icons/hicolor/scalable/apps/$icon.svg"
    return candidates.map { File(rootfs, it) }.firstOrNull { it.isFile }
}

private val ICON_TYPES = setOf("png", "svg")
