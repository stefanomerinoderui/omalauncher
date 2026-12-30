package dev.omalauncher.linux

import java.io.File

private val PIXEL_LIBRARIES = listOf("/winewayland.", "/libSDL2", "/libSDL3")

internal fun sizesItselfInPixels(
    pid: Int,
    procRoot: File = File("/proc"),
): Boolean {
    if (pid <= 0) return false
    val maps = File(procRoot, "$pid/maps")
    return runCatching { maps.useLines { lines -> lines.any { line -> PIXEL_LIBRARIES.any(line::contains) } } }.getOrDefault(true)
}
