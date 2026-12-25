package dev.omalauncher.linux

import java.io.File

private const val MANGOHUD = "usr/bin/mangohud"
private const val MANGOHUD_CONFIG = "root/.config/MangoHud/MangoHud.conf"
private const val MANGOHUD_ROWS =
    "fps,frametime,frame_timing,cpu_stats,cpu_temp,gpu_stats,gpu_temp,gpu_core_clock,ram,swap,throttling_status"

internal fun statsEnv(rootfs: File): List<String> {
    if (!File(rootfs, MANGOHUD).exists()) return listOf("DXVK_HUD=fps,compiler")
    val rows = if (File(rootfs, MANGOHUD_CONFIG).exists()) emptyList() else listOf("MANGOHUD_CONFIG=$MANGOHUD_ROWS")
    return listOf("DXVK_HUD=compiler", "MANGOHUD=1") + rows
}
