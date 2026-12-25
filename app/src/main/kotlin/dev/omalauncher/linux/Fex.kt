package dev.omalauncher.linux

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.R
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.File

class Fex(
    private val context: Context,
    private val proot: Proot,
    private val pacman: Pacman,
    private val onInstalled: () -> Unit,
) {
    var installed by mutableStateOf(false)
        private set

    var state by mutableStateOf<JobState>(JobState.Idle)
        private set

    fun refresh() {
        installed = proot.hostFile(BINARY).isFile
        proot.foreignRunner = if (installed) BINARY else null
    }

    fun managed(): List<Managed> =
        if (!installed) {
            emptyList()
        } else {
            listOf(
                Managed.asset(context, "fex/fexpacman.sh", proot.hostFile("/usr/local/bin/fexpacman"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexyay.sh", proot.hostFile("/usr/local/bin/fexyay"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexwebkit.sh", proot.hostFile("/usr/local/bin/fexwebkit"), Policy.Owned, executable = true),
            ) + fexCachePresets(proot.home)
        }

    suspend fun install() {
        if (state is JobState.Working) return
        stage()
        for (phase in PHASES) {
            val lock = if (phase.usesPacman) pacman.lock else null
            val (ok, _) = proot.trackedJob(phase.action, "sh $STAGE/install.sh ${phase.name}", lock) { state = it }
            if (!ok) return
        }
        refresh()
        onInstalled()
    }

    private fun stage() {
        val dir = proot.hostFile(STAGE)
        dir.mkdirs()
        for (name in context.assets.list("fex").orEmpty()) {
            context.assets.open("fex/$name").use { src -> File(dir, name).outputStream().use { src.copyTo(it) } }
        }
    }

    private class Phase(
        val name: String,
        @StringRes val action: Int,
        val usesPacman: Boolean,
    )

    companion object {
        const val BINARY = "/usr/bin/FEX"
        const val THUNK_STAMP = "/usr/local/share/omalauncher/fex-thunk-uuffff"
        private const val STAGE = "/usr/local/share/omalauncher/fex"

        private val PHASES =
            listOf(
                Phase("deps", R.string.linux_job_installing, usesPacman = true),
                Phase("rootfs", R.string.linux_fex_rootfs, usesPacman = false),
                Phase("build", R.string.linux_fex_building, usesPacman = false),
                Phase("config", R.string.linux_job_installing, usesPacman = false),
            )
    }
}
