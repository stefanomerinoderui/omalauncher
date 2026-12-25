package dev.omalauncher.linux.portal

import dev.omalauncher.dbus.Variant

internal const val APPEARANCE = "org.freedesktop.appearance"

private const val PREFER_DARK = 1u
private const val PREFER_LIGHT = 2u

internal fun Appearance.settings(): Map<String, Variant> =
    mapOf(
        "color-scheme" to Variant("u", if (dark) PREFER_DARK else PREFER_LIGHT),
        "accent-color" to Variant("(ddd)", accent.toList()),
    )

internal fun asksForAppearance(namespaces: List<String>) =
    namespaces.isEmpty() || namespaces.any { it.isEmpty() || it == APPEARANCE || (it.endsWith("*") && APPEARANCE.startsWith(it.dropLast(1))) }
