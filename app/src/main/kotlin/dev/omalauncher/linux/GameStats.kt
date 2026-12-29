package dev.omalauncher.linux

import android.util.Log
import dev.omalauncher.upgrade.writeAtomically
import java.io.File

private const val MANGOHUD = "usr/bin/mangohud"
private const val MANGOHUD_CONFIG = "root/.config/MangoHud/MangoHud.conf"
private const val HUD_CONFIGS = "root/.config/omalauncher/mangohud"
private val MANGOHUD_ROWS =
    listOf(
        "fps",
        "fps_metrics=avg,0.01,0.001",
        "frametime",
        "frame_timing",
        "cpu_stats",
        "cpu_temp",
        "gpu_stats",
        "gpu_temp",
        "gpu_core_clock",
        "vram",
        "ram",
        "swap",
        "throttling_status",
    )
private const val MANGOHUD_TEXT_SIZE = 24
private const val TEXT_SIZE_STEP = 2
private val TEXT_SIZES = 8..48

internal fun statsEnv(
    rootfs: File,
    stats: Boolean = true,
    shaders: Boolean = true,
): List<String> =
    when {
        stats && File(rootfs, MANGOHUD).exists() -> listOf(if (shaders) "DXVK_HUD=compiler" else "DXVK_HUD=", "MANGOHUD=1")
        stats -> listOf(if (shaders) "DXVK_HUD=fps,compiler" else "DXVK_HUD=fps")
        shaders -> listOf("DXVK_HUD=compiler")
        else -> listOf("DXVK_HUD=")
    }

class HudConfig(private val rootfs: File) {
    val installed: Boolean get() = File(rootfs, MANGOHUD).exists()

    private fun userLines(): List<String> =
        File(rootfs, MANGOHUD_CONFIG).takeIf { it.isFile }?.readLines() ?: MANGOHUD_ROWS

    fun textSize(chosen: Int?): Int =
        chosen ?: userLines().firstNotNullOfOrNull { line -> line.takeIf { keyOf(it) == "font_size" }?.substringAfter('=')?.trim()?.toIntOrNull() }
            ?: MANGOHUD_TEXT_SIZE

    fun resized(chosen: Int?, steps: Int): Int = (textSize(chosen) + steps * TEXT_SIZE_STEP).coerceIn(TEXT_SIZES)

    fun start(appId: String, visible: Boolean, textSize: Int?): List<String> {
        write(appId, visible, textSize)
        return listOf("MANGOHUD_CONFIGFILE=/$HUD_CONFIGS/$appId.conf")
    }

    fun update(appId: String, visible: Boolean, textSize: Int?) {
        if (file(appId).exists()) write(appId, visible, textSize)
    }

    private fun file(appId: String) = File(rootfs, "$HUD_CONFIGS/$appId.conf")

    private fun write(appId: String, visible: Boolean, textSize: Int?) {
        val replaced = setOfNotNull("no_display", "font_size".takeIf { textSize != null })
        val lines = userLines().filterNot { keyOf(it) in replaced } +
            listOfNotNull(textSize?.let { "font_size=$it" }, "no_display".takeUnless { visible })
        runCatching { writeAtomically(file(appId), lines.joinToString("\n", postfix = "\n").toByteArray()) }
            .onFailure { Log.w("hud", "can't write the HUD settings of $appId", it) }
    }

    private fun keyOf(line: String) = line.substringBefore('=').trim()
}
