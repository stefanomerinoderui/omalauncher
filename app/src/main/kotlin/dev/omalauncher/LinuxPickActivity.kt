package dev.omalauncher

import android.os.Bundle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.linux.portal.FilePick
import dev.omalauncher.ui.files.FilesScreen
import kotlinx.coroutines.flow.first

class LinuxPickActivity : LauncherActivity() {
    private var pick: FilePick? = null

    override fun create(savedInstanceState: Bundle?) {
        val pick = runtime.filePicks.current ?: return finishAndRemoveTask()
        this.pick = pick
        setInstantContent {
            FilesScreen(runtime, pick.request.folder ?: FilesActivity.DEFAULT_PATH, onExit = pick::cancel, pick = pick)
            LaunchedEffect(pick) {
                snapshotFlow { runtime.filePicks.current }.first { it !== pick }
                closeInstantly()
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) pick?.cancel()
        super.onDestroy()
    }
}
