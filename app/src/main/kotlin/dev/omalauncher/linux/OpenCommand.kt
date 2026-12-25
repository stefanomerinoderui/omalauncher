package dev.omalauncher.linux

import androidx.annotation.MainThread
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str

private const val DESKTOP_ENTRY = ".desktop"

class OpenCommand(
    private val find: suspend (String) -> LinuxApp?,
    private val launch: (LinuxApp) -> Unit,
) {
    @MainThread
    internal suspend fun run(args: List<String>): PhoneAnswer {
        val query = args.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return PhoneAnswer.Usage("open: an app")
        val app = find(entryId(query)) ?: return PhoneAnswer.Error("no Linux app called '$query' in the launcher")
        launch(app)
        return PhoneAnswer.Ok(Obj(mapOf("app" to Str(app.id), "name" to Str(app.name))))
    }

    private fun entryId(query: String) = if (query.endsWith(DESKTOP_ENTRY)) query.substringAfterLast('/').removeSuffix(DESKTOP_ENTRY) else query
}

internal fun List<LinuxApp>.named(query: String): LinuxApp? =
    firstOrNull { it.id.equals(query, ignoreCase = true) }
        ?: firstOrNull { it.name.equals(query, ignoreCase = true) }
        ?: firstOrNull { it.matches(query) }
