package dev.omalauncher.linux

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.R
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.File

private val ROOTFS_NAME = Regex("\"RootFS\"\\s*:\\s*\"([^\"]*)\"")

fun x86Rootfs(rootfs: File): File? {
    if (!File(rootfs, Fex.BINARY.removePrefix("/")).isFile) return null
    val home = File(rootfs, "${Proot.GUEST_HOME.removePrefix("/")}/.fex-emu")
    val config = runCatching { File(home, "Config.json").readText() }.getOrNull()
    val name = config?.let { ROOTFS_NAME.find(it)?.groupValues?.get(1) }?.ifEmpty { null } ?: "Arch"
    return File(home, "RootFS/$name").takeIf { it.isDirectory }
}

fun x86BasePackages(rootfs: File): Set<String> =
    File(rootfs, "${Fex.STAGE.removePrefix("/")}/rootfs-packages")
        .takeIf { it.isFile }
        ?.readLines()
        ?.mapNotNull { it.trim().ifEmpty { null } }
        ?.toSet()
        .orEmpty()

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
        refreshPrebuilt()
    }

    fun managed(): List<Managed> =
        if (!installed) {
            emptyList()
        } else {
            listOf(
                Managed.asset(context, "fex/fexpacman.sh", proot.hostFile("/usr/local/bin/fexpacman"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexyay.sh", proot.hostFile("/usr/local/bin/fexyay"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexwebkit.sh", proot.hostFile("/usr/local/bin/fexwebkit"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexlinks.sh", proot.hostFile("$STAGE/fexlinks.sh"), Policy.Owned),
                Managed.asset(context, "fex/rootfs-packages", proot.hostFile("$STAGE/rootfs-packages"), Policy.Owned),
            ) + fexCachePresets(proot.home)
        }

    @WorkerThread
    fun linkProgramsIfMissing() {
        if (!installed || proot.hostFile("$LINKS/bin").isDirectory) return
        runCatching { proot.run("sh $STAGE/fexlinks.sh") {} }.onFailure { Log.w(TAG, "couldn't link the x86 programs", it) }
    }

    var prebuiltAvailable by mutableStateOf(false)
        private set

    fun refreshPrebuilt() {
        prebuiltAvailable = proot.hostFile(PREBUILT).isFile
    }

    suspend fun install() = run(BUILD_PHASES)

    suspend fun installPrebuilt() = run(PREBUILT_PHASES)

    suspend fun remove() {
        if (state is JobState.Working) return
        stage()
        val (ok, _) = proot.trackedJob(R.string.linux_fex_removing, "sh $STAGE/install.sh remove", null) { state = it }
        if (!ok) return
        refresh()
        onInstalled()
    }

    private suspend fun run(phases: List<Phase>) {
        if (state is JobState.Working) return
        stage()
        for (phase in phases) {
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
        private const val TAG = "fex"
        const val BINARY = "/usr/bin/FEX"
        const val LINKS = "/usr/local/share/omalauncher/x86"
        const val THUNK_STAMP = "/usr/local/share/omalauncher/fex-thunk-uuffff"
        const val STAGE = "/usr/local/share/omalauncher/fex"
        private const val PREBUILT = "/root/fex-prebuilt.tar.zst"

        private val ROOTFS = Phase("rootfs", R.string.linux_fex_rootfs, usesPacman = false)
        private val CONFIG = Phase("config", R.string.linux_job_installing, usesPacman = false)

        private val BUILD_PHASES =
            listOf(
                Phase("deps", R.string.linux_job_installing, usesPacman = true),
                ROOTFS,
                Phase("build", R.string.linux_fex_building, usesPacman = false),
                CONFIG,
            )

        private val PREBUILT_PHASES =
            listOf(ROOTFS, Phase("prebuilt", R.string.linux_job_installing, usesPacman = false), CONFIG)
    }
}
