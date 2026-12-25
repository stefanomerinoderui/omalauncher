package dev.omalauncher.linux.portal

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.core.content.FileProvider
import dev.omalauncher.linux.Proot
import dev.omalauncher.system.cancelLinuxNotification
import dev.omalauncher.system.openUrl
import dev.omalauncher.system.replaceLinuxNotification
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.files.handOver
import dev.omalauncher.ui.files.isText
import java.io.File

class LauncherPortalHost(
    private val context: Context,
    private val proot: Proot,
    private val picks: FilePicks,
    private val onOpenFolder: (String) -> Unit,
    private val onEdit: (String) -> Unit,
    private val onKeepScreenOn: (Boolean) -> Unit,
) : PortalHost {
    override fun appearance() = Appearance(dark = !Palette.isLight, accent = Palette.accent.rgb())

    private fun Color.rgb() = Triple(red.toDouble(), green.toDouble(), blue.toDouble())

    override fun openUrl(url: String) = context.openUrl(url)

    override fun openFolder(folder: File): Boolean {
        onOpenFolder(guestPath(folder) ?: return false)
        return true
    }

    override fun openFile(file: File): Boolean {
        val path = guestPath(file) ?: return false
        if (isText(file.name, file)) {
            onEdit(path)
            return true
        }
        val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", file) }.getOrNull() ?: return false
        return context.handOver(uri, file.name, share = false)
    }

    private fun guestPath(real: File): String? {
        val filesDir = proot.filesDir.canonicalFile
        val file = if (real.startsWith(filesDir)) File(proot.filesDir, real.relativeTo(filesDir).path) else real
        return proot.guestPath(file)
    }

    override fun notify(
        replacing: Int?,
        title: String,
        text: String?,
    ) = context.replaceLinuxNotification(replacing, title, text)

    override fun cancelNotification(id: Int) = context.cancelLinuxNotification(id)

    override fun keepScreenOn(on: Boolean) = onKeepScreenOn(on)

    override suspend fun pick(request: PickRequest) = picks.pick(request)
}
