package dev.omalauncher.ui.settings

import dev.omalauncher.ui.LocalPanelScrollEnd
import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.omalauncher.Runtime
import dev.omalauncher.R
import dev.omalauncher.linux.ProgramAlerts
import dev.omalauncher.linux.AGENTS
import dev.omalauncher.linux.JobState
import dev.omalauncher.linux.LinuxState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import dev.omalauncher.system.hasPermission
import dev.omalauncher.ui.ActionsRow
import dev.omalauncher.ui.BracketAction
import dev.omalauncher.ui.JobLog
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.OverlayPanel
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.ReadingWidth
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.appDetails
import dev.omalauncher.ui.card
import dev.omalauncher.ui.passesKeys
import dev.omalauncher.ui.takesPassedKeys
import dev.omalauncher.wayland.BgraCheck
import dev.omalauncher.wayland.BgraFrames
import dev.omalauncher.wayland.HdrFrames
import dev.omalauncher.wayland.checkBgra

@Composable
fun LinuxScreen(
    runtime: Runtime,
    onDismiss: () -> Unit,
) {
    val state by runtime.bootstrap.state.collectAsState()
    OverlayPanel(stringResource(R.string.linux_title), onDismiss, contentWidth = ReadingWidth, scrollsUnderBars = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(LocalPanelScrollEnd.current).padding(horizontal = 4.dp)) {
            when (val s = state) {
                LinuxState.Checking -> BasicText(stringResource(R.string.settings_checking), style = Mono.copy(color = Palette.muted))
                LinuxState.NotInstalled -> InstallOffer(runtime)
                is LinuxState.Installing, is LinuxState.Failed -> LinuxProgress(s, runtime.bootstrap.chosenAgents, runtime::retryLinux, runtime::cancelLinux.takeIf { runtime.bootstrap.cancellable }, stringResource(R.string.linux_progress_background))
                LinuxState.Installed -> Installed(runtime)
                LinuxState.Removing -> BasicText(stringResource(R.string.linux_removing), style = Mono.copy(color = Palette.accent))
            }
        }
    }
}

/**
 * Android 13+ asks to post notifications. Its answer may never come back: on the welcome screen, becoming the home app
 * moves home to a new task, away from the dialog.
 */
@Composable
fun rememberLinuxInstall(runtime: Runtime): (List<String>) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { bins ->
        runtime.installLinux(AGENTS.filter { it.bin in bins })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !context.hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun InstallOffer(runtime: Runtime) {
    var picked by rememberSaveable { mutableStateOf(listOf(AGENTS.first().bin)) }
    val install = rememberLinuxInstall(runtime)
    BasicText(stringResource(R.string.linux_offer_title), style = Mono.copy(fontSize = TextSize.Large))
    Spacer(Modifier.height(8.dp))
    BasicText(
        stringResource(R.string.linux_offer_body),
        style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
    )
    Spacer(Modifier.height(16.dp))
    PrimaryButton(if (picked.isEmpty()) stringResource(R.string.linux_install) else pluralStringResource(R.plurals.linux_install_with_agents, picked.size, picked.size), Modifier.takesPassedKeys().passesKeys()) {
        install(picked)
    }
    Spacer(Modifier.height(24.dp))
    AgentPicker(picked) { bin -> picked = if (bin in picked) picked - bin else picked + bin }
}

@Composable
private fun Installed(runtime: Runtime) {
    val context = LocalContext.current
    val cacheKey = "${runtime.proot.rootfs.path}|${runtime.fex.installed}|${runtime.gpu.active}|${runtime.fex.state is JobState.Working}|${runtime.gpu.state is JobState.Working}"
    var size by remember(cacheKey) { mutableStateOf(RootfsSizeCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (size == null) {
            size = withContext(Dispatchers.IO) { diskUsage(runtime.proot.rootfs).also { RootfsSizeCache.put(cacheKey, it) } }
        }
    }
    var unrestrictedBattery by remember { mutableStateOf(isIgnoringBattery(context)) }
    LifecycleResumeEffect(Unit) {
        unrestrictedBattery = isIgnoringBattery(context)
        onPauseOrDispose {}
    }
    Row(
        Modifier.card(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(stringResource(R.string.linux_arch), style = Mono.copy(fontSize = TextSize.Item))
            BasicText(
                stringResource(R.string.linux_installed_size, size?.let(::formatSize) ?: stringResource(R.string.linux_measuring)),
                style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    RunningRow(runtime.linuxStopped, runtime.linuxRunning, runtime::startLinux, runtime::stopLinux)
    if (!unrestrictedBattery && !runtime.linuxStopped) {
        Spacer(Modifier.height(8.dp))
        BatteryRow(context)
    }
    if (runtime.gpu.supported && !runtime.linuxStopped) {
        Spacer(Modifier.height(8.dp))
        GpuRow(runtime)
    }
    if (!runtime.linuxStopped) {
        Spacer(Modifier.height(8.dp))
        FexRow(runtime)
    }
    Spacer(Modifier.height(8.dp))
    CpuPinningRow(runtime)
    Spacer(Modifier.height(8.dp))
    BgraFramesRow(runtime.bgraFrames)
    if (runtime.hdrFrames.supported) {
        Spacer(Modifier.height(8.dp))
        HdrFramesRow(runtime.hdrFrames)
    }
    Spacer(Modifier.height(8.dp))
    AlertsRow(runtime.programAlerts)
    Spacer(Modifier.height(16.dp))
    RemoveLinux(runtime::removeLinux)
}

private fun isIgnoringBattery(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

@Composable
private fun BatteryRow(context: Context) {
    Row(Modifier.card(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(stringResource(R.string.linux_battery_title), style = Mono.copy(fontSize = TextSize.Item))
            BasicText(
                stringResource(R.string.linux_battery_body),
                style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
            )
        }
        BracketAction(stringResource(R.string.linux_battery_open), Palette.accent, Modifier.takesPassedKeys().passesKeys()) {
            val batterySettings = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(batterySettings) }.onFailure { runCatching { context.startActivity(appDetails(context)) } }
        }
    }
}

private object RootfsSizeCache {
    private const val TTL_MS = 5 * 60 * 1000L
    private var key: String? = null
    private var bytes: Long? = null
    private var atMs: Long = 0L

    @Synchronized
    fun get(forKey: String): Long? {
        val cached = bytes ?: return null
        if (key != forKey || SystemClock.elapsedRealtime() - atMs > TTL_MS) return null
        return cached
    }

    @Synchronized
    fun put(
        forKey: String,
        value: Long,
    ) {
        key = forKey
        bytes = value
        atMs = SystemClock.elapsedRealtime()
    }
}

@Composable
private fun GpuRow(runtime: Runtime) {
    val gpu = runtime.gpu
    val state = gpu.state
    val status =
        when {
            state is JobState.Working -> stringResource(R.string.linux_job_working, stringResource(state.action))
            gpu.active -> stringResource(R.string.linux_gpu_on, gpu.device ?: "GPU")
            gpu.wanted && state is JobState.Failed -> stringResource(R.string.linux_gpu_off_failed)
            gpu.wanted -> stringResource(R.string.linux_gpu_waiting)
            state is JobState.Failed -> stringResource(R.string.linux_gpu_failed)
            else -> stringResource(R.string.linux_gpu_offer, gpu.driverLabel)
        }
    Column(Modifier.card()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText(stringResource(R.string.linux_gpu_title), style = Mono.copy(fontSize = TextSize.Item))
                BasicText(
                    status,
                    style = Mono.copy(color = if (gpu.active) Palette.green else Palette.muted, fontSize = TextSize.Small),
                )
            }
            val passed = Modifier.takesPassedKeys().passesKeys()
            when {
                state is JobState.Working -> {}
                gpu.wanted -> {
                    if (state is JobState.Failed) BracketAction(stringResource(R.string.linux_retry), Palette.accent, passed) { runtime.setGpu(true) }
                    BracketAction(stringResource(R.string.linux_gpu_turn_off), Palette.red, passed) { runtime.setGpu(false) }
                }
                else -> BracketAction(stringResource(R.string.linux_gpu_turn_on), Palette.accent, passed) { runtime.setGpu(true) }
            }
        }
        JobLog(state)
    }
}

@Composable
private fun FexRow(runtime: Runtime) {
    val fex = runtime.fex
    val state = fex.state
    var confirmRemove by remember { mutableStateOf(false) }
    val status =
        when {
            state is JobState.Working -> stringResource(R.string.linux_job_working, stringResource(state.action))
            state is JobState.Failed -> stringResource(R.string.linux_fex_failed)
            fex.installed && fex.outdated -> stringResource(R.string.linux_fex_outdated)
            fex.installed -> stringResource(R.string.linux_fex_on)
            else -> stringResource(R.string.linux_fex_offer)
        }
    Column(Modifier.card()) {
        ActionsRow(
            actions = {
                val passed = Modifier.takesPassedKeys().passesKeys()
                FlowRow(horizontalArrangement = Arrangement.End) {
                    when {
                        state is JobState.Working -> {}
                        state is JobState.Failed -> BracketAction(stringResource(R.string.linux_retry), Palette.accent, passed, runtime::installFex)
                        fex.installed -> {
                            if (fex.outdated && fex.prebuiltAvailable) {
                                BracketAction(stringResource(R.string.linux_fex_from_file), Palette.accent, passed, runtime::installFexPrebuilt)
                            }
                            BracketAction(stringResource(R.string.linux_fex_rebuild), Palette.muted, passed, runtime::installFex)
                            BracketAction(stringResource(R.string.linux_fex_remove), Palette.red, passed) { confirmRemove = true }
                        }
                        else -> {
                            if (fex.prebuiltAvailable) {
                                BracketAction(stringResource(R.string.linux_fex_from_file), Palette.accent, passed, runtime::installFexPrebuilt)
                            }
                            BracketAction(stringResource(R.string.linux_fex_install), Palette.accent, passed, runtime::installFex)
                        }
                    }
                }
            },
        ) {
            Column {
                BasicText(stringResource(R.string.linux_fex_title), style = Mono.copy(fontSize = TextSize.Item))
                BasicText(
                    status,
                    style = Mono.copy(color = if (fex.installed && state !is JobState.Failed) Palette.green else Palette.muted, fontSize = TextSize.Small),
                )
            }
        }
        if (confirmRemove && fex.installed && state !is JobState.Working) {
            Row {
                BracketAction(stringResource(R.string.linux_remove_confirm), Palette.red, Modifier.passesKeys()) {
                    confirmRemove = false
                    runtime.removeFex()
                }
                BracketAction(stringResource(R.string.linux_cancel), Palette.muted, Modifier.passesKeys()) { confirmRemove = false }
            }
        }
        JobLog(state)
    }
}

@Composable
private fun CpuPinningRow(runtime: Runtime) {
    val proot = runtime.proot
    SwitchRow(R.string.linux_cpu_pinning_title, R.string.linux_cpu_pinning_on, R.string.linux_cpu_pinning_off, proot.cpuPinning, proot::changeCpuPinning)
}

@Composable
private fun BgraFramesRow(frames: BgraFrames) {
    val root = LocalView.current.rootView as ViewGroup
    val scope = rememberCoroutineScope()
    val off =
        when (frames.refusal) {
            BgraCheck.Broken -> R.string.linux_bgra_broken
            BgraCheck.Unknown -> R.string.linux_bgra_unknown
            else -> R.string.linux_bgra_off
        }
    SwitchRow(R.string.linux_bgra_title, R.string.linux_bgra_on, off, frames.on) { on ->
        if (on) scope.launch { frames.turnOn { checkBgra(root) } } else frames.turnOff()
    }
}

@Composable
private fun HdrFramesRow(frames: HdrFrames) = SwitchRow(R.string.linux_hdr_title, R.string.linux_hdr_on, R.string.linux_hdr_off, frames.on, frames::change)

@Composable
private fun AlertsRow(alerts: ProgramAlerts) =
    SwitchRow(R.string.linux_alerts_title, R.string.linux_alerts_on, R.string.linux_alerts_off, alerts.on, alerts::change)

@Composable
private fun SwitchRow(
    @StringRes title: Int,
    @StringRes onText: Int,
    @StringRes offText: Int,
    on: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(Modifier.card(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(stringResource(title), style = Mono.copy(fontSize = TextSize.Item))
            BasicText(
                stringResource(if (on) onText else offText),
                style = Mono.copy(color = if (on) Palette.green else Palette.muted, fontSize = TextSize.Small),
            )
        }
        val passed = Modifier.takesPassedKeys().passesKeys()
        if (on) {
            BracketAction(stringResource(R.string.linux_gpu_turn_off), Palette.red, passed) { change(false) }
        } else {
            BracketAction(stringResource(R.string.linux_gpu_turn_on), Palette.accent, passed) { change(true) }
        }
    }
}

/** The rootfs is full of absolute guest links. */
private fun diskUsage(dir: File): Long {
    var total = 0L
    runCatching {
        Files.walkFileTree(
            dir.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ) = FileVisitResult.CONTINUE
            },
        )
    }
    return total
}

private fun formatSize(bytes: Long): String =
    if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"
