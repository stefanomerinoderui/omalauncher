package dev.omalauncher.wayland

import android.view.Display

fun Display.fastestRefreshRate(): Float = supportedModes.filter { it.physicalWidth == mode.physicalWidth }.maxOfOrNull { it.refreshRate } ?: refreshRate
