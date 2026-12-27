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

fun isManagedProtonInstalled(home: File): Boolean {
    if (File(home, ".local/share/omalauncher/proton/current/proton").isFile) return true
    val runtime = File(home, ".local/share/com.epicgames.eglv2/compat/runtime")
    return runtime.listFiles { f -> f.isDirectory && f.name.startsWith("GE-Proton") && File(f, "proton").isFile }.orEmpty().isNotEmpty()
}

private val FEX_COMMIT = Regex("(?m)^COMMIT=(\\w+)$")

internal fun isFexProcess(
    pid: Int,
    procRoot: File = File("/proc"),
): Boolean {
    if (pid <= 0) return false
    val dir = File(procRoot, pid.toString())
    val cmd = runCatching { File(dir, "cmdline").readBytes() }.getOrNull()
    if (cmd != null && cmd.isNotEmpty()) {
        val args = String(cmd, Charsets.UTF_8).split('\u0000')
        if (args.any { it == Fex.BINARY || it.endsWith(Fex.BINARY) }) return true
    }
    val maps = runCatching { File(dir, "maps").useLines { lines -> lines.any { it.trimEnd().endsWith(Fex.BINARY) } } }.getOrDefault(false)
    return maps
}

fun fexVersion(
    installScript: String,
    assets: Collection<String>,
): String {
    val commit = requireNotNull(FEX_COMMIT.find(installScript)) { "fex/install.sh names no COMMIT" }.groupValues[1]
    val patches = assets.filter { it.startsWith("0") && it.endsWith(".patch") }.sorted()
    return (listOf(commit) + patches).joinToString("\n")
}

class Fex(
    private val context: Context,
    private val proot: Proot,
    private val pacman: Pacman,
    private val onInstalled: () -> Unit,
) {
    var installed by mutableStateOf(false)
        private set

    var outdated by mutableStateOf(false)
        private set

    var state by mutableStateOf<JobState>(JobState.Idle)
        private set

    private val currentVersion by lazy {
        val script = context.assets.open("fex/install.sh").bufferedReader().use { it.readText() }
        fexVersion(script, context.assets.list("fex").orEmpty().toList())
    }

    fun refresh() {
        installed = proot.hostFile(BINARY).isFile
        outdated = installed && installedVersion() != currentVersion
        proot.foreignRunner = if (installed) BINARY else null
        refreshPrebuilt()
    }

    private fun installedVersion(): String? = runCatching { proot.hostFile(VERSION).readText().trim() }.getOrNull()

    fun managed(): List<Managed> =
        if (!installed) {
            emptyList()
        } else {
            listOf(
                Managed.asset(context, "fex/fexpacman.sh", proot.hostFile("/usr/local/bin/fexpacman"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexyay.sh", proot.hostFile("/usr/local/bin/fexyay"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexwebkit.sh", proot.hostFile("/usr/local/bin/fexwebkit"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexsteam.sh", proot.hostFile("/usr/local/bin/fexsteam"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/fexproton.sh", proot.hostFile("/usr/local/bin/fexproton"), Policy.Owned, executable = true),
                Managed.asset(context, "fex/epic-parent.c", proot.hostFile("$STAGE/epic-parent.c"), Policy.Owned),
                Managed.asset(context, "fex/peshare.c", proot.hostFile("$STAGE/peshare.c"), Policy.Owned),
                Managed.asset(context, "fex/fexlinks.sh", proot.hostFile("$STAGE/fexlinks.sh"), Policy.Owned),
                Managed.asset(context, "fex/rootfs-packages", proot.hostFile("$STAGE/rootfs-packages"), Policy.Owned),
            ) + fexCachePresets(proot.home)
        }

    @WorkerThread
    fun protonInstalled(): Boolean = isManagedProtonInstalled(proot.home)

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
        private const val VERSION = "/usr/local/share/omalauncher/fex-version"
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
