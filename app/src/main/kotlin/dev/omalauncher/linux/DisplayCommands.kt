package dev.omalauncher.linux

import dev.omalauncher.linux.PhoneBridge.PhoneAnswer
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.bool

class DisplayCommands(
    private val catalog: LinuxAppCatalog,
) {
    internal fun run(args: List<String>): PhoneAnswer {
        val query = args.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return PhoneAnswer.Usage("display: an app, and optionally one of ${AppDisplay.SETTINGS.joinToString(", ")}")
        val app = find(query) ?: return PhoneAnswer.Error("no Linux app called '$query' in the launcher")
        args.getOrNull(1)?.let { setting ->
            val next = catalog.displayOf(app).with(setting) ?: return PhoneAnswer.Usage("display: one of ${AppDisplay.SETTINGS.joinToString(", ")}")
            catalog.setDisplay(app, next)
        }
        val now = catalog.displayOf(app)
        return PhoneAnswer.Ok(Obj(mapOf("app" to Str(app.id), "name" to Str(app.name), "orientation" to Str(now.orientationWord), "fullscreen" to bool(now.fullscreen), "game" to bool(now.game))))
    }

    private fun find(query: String): LinuxApp? =
        catalog.apps.firstOrNull { it.id.equals(query, ignoreCase = true) }
            ?: catalog.apps.firstOrNull { it.name.equals(query, ignoreCase = true) }
            ?: catalog.apps.firstOrNull { it.matches(query) }
}
