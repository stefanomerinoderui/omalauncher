package dev.omalauncher

import dev.omalauncher.linux.launcherBinds
import dev.omalauncher.ui.WaylandKeys
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import android.app.ActivityManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.edit
import androidx.core.net.toUri
import android.widget.Toast
import dev.omalauncher.linux.LauncherCommands
import dev.omalauncher.linux.PhoneCommands
import dev.omalauncher.linux.AGENTS
import dev.omalauncher.linux.Agent
import dev.omalauncher.linux.AgentStore
import dev.omalauncher.linux.AppDisplay
import dev.omalauncher.linux.AppRemoval
import dev.omalauncher.linux.AppOrientation
import dev.omalauncher.linux.AudioBridge
import dev.omalauncher.linux.Bootstrap
import dev.omalauncher.linux.DisplayCommands
import dev.omalauncher.linux.EDIT_COMMAND
import dev.omalauncher.linux.FILES_COMMAND
import dev.omalauncher.linux.LaunchTracker
import dev.omalauncher.linux.OMATERMINAL_COMMAND
import dev.omalauncher.linux.TERMINAL_COMMAND
import dev.omalauncher.linux.VOICE_COMMAND
import dev.omalauncher.linux.AppImages
import dev.omalauncher.linux.Gpu
import dev.omalauncher.linux.InstallCommand
import dev.omalauncher.linux.LinuxApp
import dev.omalauncher.linux.LinuxAppList
import dev.omalauncher.linux.LinuxDns
import dev.omalauncher.linux.LinuxState
import dev.omalauncher.linux.MissingApp
import dev.omalauncher.linux.MissingApps
import dev.omalauncher.linux.OpenBridge
import dev.omalauncher.linux.OpenCommand
import dev.omalauncher.linux.ProgramWindow
import dev.omalauncher.linux.WindowsCommand
import dev.omalauncher.linux.PhoneBridge
import dev.omalauncher.linux.PhoneHeat
import dev.omalauncher.linux.ScreenCommands
import dev.omalauncher.system.ScreenApps
import dev.omalauncher.linux.ComputerLink
import dev.omalauncher.linux.DeviceSync
import dev.omalauncher.linux.Pacman
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.SessionBus
import dev.omalauncher.linux.statsEnv
import dev.omalauncher.linux.SystemUpdates
import dev.omalauncher.linux.LauncherFont
import dev.omalauncher.linux.TerminalFont
import dev.omalauncher.linux.bundledIcons
import dev.omalauncher.linux.defaultApps
import dev.omalauncher.linux.rootFlags
import dev.omalauncher.linux.matches
import dev.omalauncher.linux.ofWindow
import dev.omalauncher.linux.run
import dev.omalauncher.linux.portal.FilePicks
import dev.omalauncher.linux.portal.LauncherPortalHost
import dev.omalauncher.linux.portal.SessionPortal
import dev.omalauncher.linux.shellQuote
import dev.omalauncher.theme.Style
import dev.omalauncher.theme.StyleStore
import dev.omalauncher.theme.ThemeStore
import dev.omalauncher.theme.WallpaperFile
import dev.omalauncher.theme.wallpaperProblems
import dev.omalauncher.ui.home.Gestures
import dev.omalauncher.ui.KeyboardBridge
import dev.omalauncher.graphics.Thumbnails
import dev.omalauncher.voice.Parakeet
import dev.omalauncher.voice.Speaker
import dev.omalauncher.voice.VoiceSession
import dev.omalauncher.ui.home.TerminalTiles
import dev.omalauncher.ui.terminal.FontFilesCache
import dev.omalauncher.ui.terminal.TerminalWindows
import dev.omalauncher.terminal.TerminalLibrary
import dev.omalauncher.wayland.HungWindows
import dev.omalauncher.ui.WindowManager
import dev.omalauncher.ui.ShortcutLooks
import dev.omalauncher.upgrade.Provisioner
import dev.omalauncher.wayland.AndroidClipboard
import dev.omalauncher.wayland.Client
import dev.omalauncher.linux.GuestImages
import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.Size
import dev.omalauncher.wayland.BgraFrames
import dev.omalauncher.wayland.HdrFrames
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.wayland.fastestRefreshRate
import dev.omalauncher.widgets.render.ShaderGuard
import dev.omalauncher.widgets.Shortcut
import dev.omalauncher.widgets.WidgetEngine
import dev.omalauncher.widgets.WidgetSpec
import dev.omalauncher.widgets.app
import dev.omalauncher.widgets.lang.Program
import dev.omalauncher.widgets.runtime.Dictation
import dev.omalauncher.widgets.runtime.PhoneLocation
import dev.omalauncher.widgets.runtime.StepCounter
import dev.omalauncher.widgets.runtime.PhoneCalendar
import dev.omalauncher.widgets.runtime.NotificationDots
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import dev.omalauncher.apps.appOf
import dev.omalauncher.apps.AndroidAppCatalog
import dev.omalauncher.apps.AppUsage
import dev.omalauncher.linux.LinuxAppCatalog
import dev.omalauncher.backup.Backup
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.storage.PhoneFolders
import dev.omalauncher.linux.Fex
import dev.omalauncher.linux.isFexProcess
import dev.omalauncher.linux.isSteamGameWindow
import dev.omalauncher.linux.steamGameWindowOf
import dev.omalauncher.linux.sizesItselfInPixels
import dev.omalauncher.linux.autostartCommands
import dev.omalauncher.linux.FloatingWindows
import dev.omalauncher.linux.GamepadBridge
import dev.omalauncher.linux.ProgramAlerts
import dev.omalauncher.linux.ProgramProblem
import dev.omalauncher.linux.fexOptionsEnv
import dev.omalauncher.xwayland.XwaylandSession
import dev.omalauncher.theme.LauncherStyle

private val GAME_ENV =
    listOf(
        "DXVK_CONFIG=dxgi.maxFrameLatency = 1; d3d9.maxFrameLatency = 1; dxgi.maxDeviceMemory = 1536; dxgi.maxSharedMemory = 512; dxvk.numCompilerThreads = 2",
        "FEX_VECTORTSOENABLED=0",
        "FEX_MEMCPYSETTSOENABLED=0",
        "FEX_HALFBARRIERTSOENABLED=1",
        "PULSE_LATENCY_MSEC=60",
    )

class Runtime(
    private val context: Context,
) {
    val proot = Proot(context, launcherBinds(context))
    val gamepad = GamepadBridge(proot.padStreams, proot.padRumble)
    val wm = WindowManager()
    val bgraFrames = BgraFrames(context)
    val hdrFrames = HdrFrames(context)
    val server = WaylandServer(proot.waylandSocket.path, wm, bgraFrames::on, hdrFrames::peakNits).also { wm.server = it }
    private val guestImages = GuestImages(context, File(proot.tmpDir, "clipboard"), proot::guestPath)
    val keyboard = KeyboardBridge(WaylandKeys(wm), guestImages)
    val terminals = TerminalTiles(this)
    val style = StyleStore(context)
    val terminalFont = TerminalFont(proot, style)
    val launcherFont = LauncherFont(proot, style, context.resources).also { it.restore() }
    val gestures = Gestures(context, style) { appOf(this, it)?.spoken }
    val linuxApps = LinuxAppCatalog(context, proot)
    val androidApps = AndroidAppCatalog(context)
    val usage = AppUsage(context)
    val themes = ThemeStore(context, proot, style, isLinux = { linux }, onConfigChanged = ::syncGuest)
    val audio = AudioBridge(proot)
    private val phoneHeat = PhoneHeat(context, proot.runtimeDir)
    val filePicks = FilePicks { InstantActivity.startInstantly(context, Intent(context, LinuxPickActivity::class.java)) }
    var programKeepsScreenOn by mutableStateOf(false)
        private set
    private val portalHost = LauncherPortalHost(context, proot, filePicks, onOpenFolder = ::openFiles, onEdit = ::edit, onKeepScreenOn = { programKeepsScreenOn = it })
    private val portal by lazy { SessionPortal(proot.rootfs, portalHost, scope) }
    private val sessionBus = SessionBus(proot, onReady = { portal.connect(it) })
    private val xwayland = XwaylandSession(proot, server)
    private val openBridge =
        OpenBridge(
            context,
            proot,
            onOpenFiles = ::openFiles,
            onOpenVoice = ::openVoice,
            onOpenTerminal = { scope.launch { openOmaterminal() } },
            onEdit = ::edit,
        )
    val agents = AgentStore(proot, text = { id, arg -> context.getString(id, arg) }, onChanged = ::syncGuest)
    val pacman = Pacman(context, proot)
    val widgets = WidgetEngine(context, proot, this)
    val missingApps = MissingApps(LinuxAppList(context.filesDir), pacman) { widgets.missing.values.flatten() }

    internal val shaderGuard by lazy { ShaderGuard.of(context) }

    val dictation = Dictation(context)

    val location = PhoneLocation(context)

    val calendar = PhoneCalendar(context)

    val steps = StepCounter(context)

    val phoneFolders = PhoneFolders(context)

    val backup by lazy { Backup(context, proot, pacman) }

    /** `omalauncher` in the guest; `phone` is its old name. */
    val screenApps by lazy { ScreenApps(context) }

    private val screenCommands by lazy {
        ScreenCommands(ScreenAgent.declared(context), { ScreenAgent.control }, screenApps, save = { path, png ->
            proot.guestFile(path)?.takeIf { it.parentFile?.isDirectory == true }?.let { file ->
                runCatching { file.writeBytes(png) }.getOrNull()?.let { proot.guestFs.normalize(path) }
            }
        })
    }

    private val phoneCommands by lazy { PhoneCommands(context, proot, location, calendar, phoneFolders, DisplayCommands(linuxApps), OpenCommand(linuxApps::find, { app -> launch(app) }), InstallCommand(pacman.sources), WindowsCommand { wm.appWindows.map { ProgramWindow(it.pid, it.appId, it.title) } }) { screenCommands } }

    private val launcherCommands by lazy { LauncherCommands(steps, { widgets.airpods }, { widgets.surroundings }, { computerLink }, { deviceSync }) }

    private val phoneBridge by lazy { PhoneBridge(context, proot, phoneCommands.all + launcherCommands.all, LauncherCommands.UNLISTED, scope) }

    /** Computers linked through the Omarchy plugin, over SSH to the guest. */
    val computerLink: ComputerLink by lazy { ComputerLink(context, proot, widgets, themes, scope, { deviceSync.devices.isNotEmpty() }).also { it.onPauseChanged = { deviceSync.pauseChanged() } } }

    val deviceSync: DeviceSync by lazy { DeviceSync(context, proot, { computerLink.phoneId }, { computerLink.paused }, scope) }

    val speaker = Speaker(context)

    private val voiceSession = lazy { VoiceSession(context, proot, agents, speaker) }
    val voice by voiceSession

    init {
        agents.release = { agent -> voiceSession.isInitialized() && voice.release(agent.bin) }
    }
    val updates = SystemUpdates(proot, pacman, agents)

    val launcherUpdates = LauncherUpdates(context)

    val announcements = dev.omalauncher.net.Announcements(context)
    val gitHubStars = dev.omalauncher.net.GitHubStars(context)
    val hallOfFame = dev.omalauncher.ui.settings.HallOfFamePosts(context)
    val gpu = Gpu(context, proot, pacman)
    val programAlerts = ProgramAlerts(context)
    val fex = Fex(context, proot, pacman, onInstalled = { provisioner.sync() })

    private val dns = LinuxDns(context, proot.rootfs)

    private val launcherFiles = Provisioner(proot.filesDir, LauncherData.LAUNCHER_MANIFEST, listOf(widgets::managed, style::managed))

    private val provisioner: Provisioner =
        Provisioner(
            proot.filesDir,
            LauncherData.GUEST_MANIFEST,
            listOf(
                { defaultApps(proot.applications, omaterminal = TerminalLibrary.available) },
                { rootFlags(proot.home) },
                { bundledIcons(context, proot.home) },
                openBridge::managed,
                { phoneBridge.managed() },
                { computerLink.managed() },
                { deviceSync.managed() },
                proot::managed,
                pacman::managed,
                { fex.managed() },
                agents::managed,
                themes::managed,
                widgets::guestManaged,
            ),
        )
    val bootstrap = Bootstrap(context, proot, agents, pacman, provisioner)

    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> Log.e(TAG, "background job failed", e) })

    val looks = ShortcutLooks(context, androidApps, linuxApps, widgets, scope)

    val terminalWindows = TerminalWindows(proot, scope, FontFilesCache { File(context.cacheDir, "terminal-fonts") })
    private var started = false
    private var prepared = false

    private val prefs = LauncherData.prefs(context)

    /** Installs from before Linux was optional count as done. */
    var launcherReady by mutableStateOf(prefs.getBoolean(SETUP_DONE, false) || bootstrap.wanted)
        private set

    private var linux by mutableStateOf(false)

    val linuxRunning get() = linux

    private var linuxJob: Job? = null

    var linuxStopped by mutableStateOf(prefs.getBoolean(LINUX_STOPPED, false))
        private set

    private fun saveStopped(stopped: Boolean) {
        linuxStopped = stopped
        prefs.edit { putBoolean(LINUX_STOPPED, stopped) }
    }

    private suspend fun reportWallpaperProblems() {
        var known = emptyList<String>()
        snapshotFlow { Triple(style.style, themes.current, widgets.specs.toList()) to style.errors }
            .collectLatest { (inputs, errors) ->
                val (style, theme, specs) = inputs
                if (theme == null || specs.isEmpty()) return@collectLatest
                val files = specs.associate { it.file.name to WallpaperFile(it.kind, it.program != null) }
                val problems = withContext(Dispatchers.IO) { wallpaperProblems(style, theme.name, files) { theme.backgroundNamed(it) != null } }
                val solved = known - problems.toSet()
                known = problems
                if (solved.isNotEmpty()) this.style.solved(solved)
                (problems - errors.toSet()).forEach(this.style::report)
            }
    }

    init {
        proot.stopped = linuxStopped
        // Saved, so removing Linux later doesn't bring the first-run screen back.
        if (launcherReady) prefs.edit { putBoolean(SETUP_DONE, true) }
        // Android's share sheet lists Linux only while it's installed; ShareInActivity's alias starts off
        scope.launch {
            bootstrap.state.collect { state ->
                when (state) {
                    LinuxState.Installed -> ShareInActivity.listedInShareSheet(context, true)
                    LinuxState.NotInstalled, LinuxState.Removing -> ShareInActivity.listedInShareSheet(context, false)
                    else -> Unit
                }
            }
        }
        themes.loadPalette()
        style.onExternalChange = { old, new ->
            val changed = new.changed(old)
            if (Style.THEME.key in changed || Style.BACKGROUND.key in changed) scope.launch { themes.followStyle() }
        }
        scope.launch {
            snapshotFlow { style.style[Style.TERMINAL_FONT] to style.style[Style.TERMINAL_TEXT] }.drop(1).collect { terminalFont.write() }
        }
        scope.launch {
            snapshotFlow { style.style[Style.FONT] }.drop(1).collect { launcherFont.apply() }
        }
        scope.launch { reportWallpaperProblems() }
        androidApps.iconsFirst = {
            usage.recent.take(20).filter { it.startsWith("a:") }.mapTo(HashSet()) { it.substringAfter(':') } + widgets.shortcuts.items.mapNotNull(looks::androidKeyOf)
        }
        androidApps.iconPack = style.style[Style.ICON_PACK]
        scope.launch {
            snapshotFlow { style.style[Style.ICON_PACK] }.drop(1).collect { androidApps.iconPack = it }
        }
        androidApps.start()
        keyboard.onShortcut = { code ->
            when (code) {
                KeyEvent.KEYCODE_ENTER -> true.also { terminal(null, "Terminal") }
                KeyEvent.KEYCODE_W -> wm.focused?.let { wm.close(it) } != null
                else -> false
            }
        }
        wm.created = { window -> if (followsTerminalFont(window.appId)) terminalFont.track(window) }
        wm.focusGained = { window -> wm.zoom(window, terminalFont.catchUp(window)) }
        wm.floats = { window -> floatingWindows && appOf(window)?.let { linuxApps.floatingOf(it) && !linuxApps.displayOf(it).fullscreen } == true }
        wm.openAppWindow = { handle, floating ->
            // Recents shows the activity's manifest label, not the task description's: hence the aliases in the manifest.
            val window = wm.windowByHandle(handle)
            val name = window?.let { displayName(it.appId, it.title) }
            openWindowTask(name, agentOf(window?.appId.orEmpty(), name), "omarchy://window/$handle", floating)
        }
    }

    val floatingWindows by lazy { FloatingWindows.supported(context) }

    private fun openWindowTask(
        name: String?,
        agent: Agent?,
        uri: String,
        floating: Size? = null,
    ) {
        val activity =
            when (name) {
                "Terminal" -> "TerminalWindow"
                OMATERMINAL_COMMAND -> "OmaterminalWindow"
                "btop" -> "BtopWindow"
                else -> agent?.windowAlias ?: "LinuxWindowActivity"
            }
        InstantActivity.startInstantly(
            context,
            Intent()
                .setClassName(context, "dev.omalauncher.$activity")
                .setData(uri.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            floating?.let { FloatingWindows.bounds(it, screenSize(), context.resources.displayMetrics.density) },
        )
    }

    fun start() {
        if (started) return
        started = true
        if (ScreenAgent.declared(context)) screenApps.forgetUnless(ScreenAgent.enabled(context))
        scope.launch {
            withContext(Dispatchers.IO) {
                launcherFiles.sync()
                agents.load()
            }
            if (bootstrap.wanted) scope.launch { linuxApps.refresh() } else linuxApps.listed = true
            widgets.start()
            themes.load()
            style.start()
            if (launcherReady) scope.launch { themes.ensureReleaseRetrying() }
            when {
                !bootstrap.wanted -> bootstrap.run()
                linuxStopped && bootstrap.installedWhileStopped() -> Unit
                else -> {
                    if (linuxStopped) {
                        saveStopped(false)
                        proot.stopped = false
                    }
                    runLinux { bootstrap.run() }
                }
            }
        }
    }

    fun finishWelcome() {
        prefs.edit { putBoolean(SETUP_DONE, true) }
        launcherReady = true
        scope.launch { themes.ensureReleaseRetrying() }
    }

    fun installLinux(agents: List<Agent>) = runLinux { bootstrap.install(agents) }

    fun retryLinux() = if (linuxStopped) startLinux() else runLinux { bootstrap.run() }

    fun cancelLinux() {
        val install = linuxJob
        if (!bootstrap.cancel()) return
        linuxJob =
            scope.launch {
                install?.cancel()
                withContext(Dispatchers.IO) { proot.killAll() }
                install?.join()
                bootstrap.remove()
                setService(false)
            }
    }

    private fun runLinux(work: suspend () -> Unit) {
        if (linuxJob?.isActive == true) return
        linuxJob = scope.launch { withService(work) }
    }

    private suspend fun withService(work: suspend () -> Unit) {
        setService(true)
        withContext(Dispatchers.IO) {
            if (!prepared) {
                proot.prepare()
                prepared = true
            }
        }
        work()
        if (bootstrap.isInstalled) onLinuxReady() else setService(false)
    }

    fun stopLinux() {
        if (linuxStopped || !bootstrap.isInstalled) return
        saveStopped(true)
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                linux = false
                widgets.linuxChanged(false)
                audio.stop()
                sessionBus.stop()
                xwayland.stop()
                computerLink.linuxChanged(false)
                deviceSync.linuxChanged(false)
                withContext(Dispatchers.IO) { proot.stop() }
                setService(false)
            }
    }

    fun startLinux() {
        if (!linuxStopped) return
        saveStopped(false)
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                proot.stopped = false
                withService { bootstrap.run() }
            }
    }

    fun removeLinux() {
        if (!bootstrap.isInstalled || linuxJob?.isActive == true) return
        linuxJob =
            scope.launch {
                linux = false
                launcherFont.forget()
                widgets.linuxChanged(false)
                audio.stop()
                sessionBus.stop()
                xwayland.stop()
                computerLink.linuxChanged(false)
                deviceSync.linuxChanged(false)
                withContext(Dispatchers.IO) { proot.killAll() }
                bootstrap.remove()
                withContext(Dispatchers.IO) {
                    updates.forget()
                    agents.load()
                }
                gpu.turnOff()
                linuxApps.clear()
                setService(false)
                saveStopped(false)
                proot.stopped = false
            }
    }

    private fun setService(on: Boolean) {
        // Android 12+ refuses a foreground service started from the background; the work then goes on without it.
        runCatching { LinuxService.set(context, on) }.onFailure { Log.w(TAG, "cannot start the service", it) }
    }

    private fun syncGuest() {
        if (linux) provisioner.sync()
    }

    private var servicesStarted = false

    private suspend fun onLinuxReady() {
        if (linux) return
        if (!servicesStarted) {
            servicesStarted = true
            updateOutput()
            val clipboard = AndroidClipboard(context, guestImages, server::clipboardChanged)
            synchronized(server) { server.selection.system = clipboard }
            context.getSystemService(DisplayManager::class.java).registerDisplayListener(outputFollowsDisplay, Handler(Looper.getMainLooper()))
            context.registerComponentCallbacks(
                object : ComponentCallbacks {
                    override fun onConfigurationChanged(newConfig: Configuration) = updateOutput()

                    @Deprecated("Deprecated in Java")
                    override fun onLowMemory() = Unit
                },
            )
            withContext(Dispatchers.IO) {
                server.start()
                proot.procShim.start()
                phoneHeat.start()
                openBridge.start()
                phoneBridge.start()
                dns.start()
                proot.routes.start()
            }
        } else {
            terminalFont.write()
        }
        linux = true
        scope.launch { launcherFont.apply() }
        scope.launch { refreshApps() }
        themes.renderGuest()
        withContext(Dispatchers.IO) {
            fex.refresh()
            provisioner.sync()
            fex.linkProgramsIfMissing()
            audio.start()
            sessionBus.start()
            xwayland.start()
            synchronized(server) { server.input.setKeymap(proot.keymap.path) }
            agents.load()
        }
        widgets.linuxChanged(true)
        computerLink.linuxChanged(true)
        deviceSync.linuxChanged(true)
        refreshApps()
        withContext(Dispatchers.IO) { updates.load() }
        runAutostart()
        scope.launch {
            bootstrap.runBacklog()
            updates.check()
        }
        scope.launch { gpu.recheck() }
        server.offersPointerCapture = { !fex.installed || proot.hostFile(Fex.THUNK_STAMP).exists() }
        server.takesEveryEvent = { client -> !fex.installed || !isFexProcess(client.pid) }
        server.sizesItselfInPixels = { client -> sizesItselfInPixels(client.pid) }
        server.clientConnected = ::pinOutputForOpeningGame
        server.clientLeft = { client -> scope.launch { gameOpened { it == client } } }
        scope.launch { snapshotFlow { gpu.active }.collect { updateOutput() } }
    }

    fun installFex() {
        if (linux) scope.launch { fex.install() }
    }

    private var autostarted = false

    private suspend fun runAutostart() {
        if (autostarted) return
        autostarted = true
        val commands = withContext(Dispatchers.IO) { autostartCommands(proot.hostFile("${Proot.GUEST_HOME}/.config/autostart")) }
        commands.forEach(::launchApp)
    }

    fun installFexPrebuilt() {
        if (linux) scope.launch { fex.installPrebuilt() }
    }

    fun removeFex() {
        if (linux) scope.launch { fex.remove() }
    }

    fun setGpu(on: Boolean) {
        if (!linux) return
        if (on) scope.launch { gpu.turnOn() } else gpu.turnOff()
    }

    fun checkUpdates() {
        if (linux) scope.launch { updates.check(force = true) }
        launcherUpdates.check(force = true)
    }

    fun updateSystem() {
        scope.launch {
            updates.updateAll()
            refreshApps()
        }
    }

    private val outputFollowsDisplay =
        object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) updateOutput()
            }
        }

    private val pinnedOutputs = LinkedHashMap<Any, AppOrientation>()

    @MainThread
    fun pinOutput(
        owner: Any,
        orientation: AppOrientation?,
    ) {
        if (orientation == null) pinnedOutputs.remove(owner) else pinnedOutputs[owner] = orientation
        updateOutput()
    }

    private val openingGames = HashMap<Client, String>()

    @WorkerThread
    private fun pinOutputForOpeningGame(client: Client) {
        val game = steamGameWindowOf(client.pid) ?: return
        runBlocking(Dispatchers.Main) {
            if (wm.appWindows.any { it.appId.equals(game, ignoreCase = true) }) return@runBlocking
            openingGames[client] = game
            pinOutput(client, displayOf(game)?.orientation ?: AppOrientation.LANDSCAPE)
        }
    }

    @MainThread
    private fun gameOpened(which: (Client) -> Boolean) =
        openingGames.keys.filter(which).forEach { client ->
            openingGames -= client
            pinOutput(client, null)
        }

    @MainThread
    fun opened(window: XdgToplevel) {
        appOf(window)?.let { pinOutput(it.id, null) }
        gameOpened { openingGames[it].equals(window.appId, ignoreCase = true) }
    }

    private fun display(): Display? = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    /** Android gives the app the size of its front window, not the screen's, while that window floats. */
    private fun screenSize(): Size {
        val size = Point()
        @Suppress("DEPRECATION")
        display()?.getRealSize(size)
        val metrics = context.resources.displayMetrics
        return if (size.x > 0) Size(size.x, size.y) else Size(metrics.widthPixels, metrics.heightPixels)
    }

    private fun updateOutput() {
        val metrics = context.resources.displayMetrics
        val screen = screenSize()
        val long = maxOf(screen.width, screen.height)
        val short = minOf(screen.width, screen.height)
        val (width, height) =
            when (pinnedOutputs.values.lastOrNull()) {
                AppOrientation.LANDSCAPE -> long to short
                AppOrientation.PORTRAIT -> short to long
                null -> screen.width to screen.height
            }
        val mmPerPx = 25.4f / metrics.xdpi
        val scale = outputScale()
        val refresh = display()?.takeIf { gpu.active }?.fastestRefreshRate() ?: 60f
        server.updateOutput(OutputInfo(width, height, scale, (width * mmPerPx).toInt(), (height * mmPerPx).toInt(), (refresh * 1000).roundToInt()))
        terminalFont.update(metrics.density, context.resources.configuration.fontScale, scale, metrics.widthPixels)
    }

    /** wl_output scales are integers. */
    private fun outputScale() =
        context.resources.displayMetrics.density
            .toInt()
            .coerceIn(1, 4)

    fun retryUpdates() {
        if (linux) scope.launch { bootstrap.runBacklog() }
    }

    private var screens = 0

    fun screenStarted() {
        if (screens++ == 0) proot.procShim.setActive(true)
        if (linux) scope.launch { updates.check() }
    }

    fun screenStopped() {
        screens = (screens - 1).coerceAtLeast(0)
        if (screens == 0) proot.procShim.setActive(false)
    }

    val appsListed get() = androidApps.listed && linuxApps.listed && widgets.allLoaded

    fun installMissing(apps: List<MissingApp>) {
        scope.launch {
            missingApps.install(apps)
            packagesChanged()
        }
    }

    suspend fun packagesChanged() {
        widgets.recheckDependencies()
        refreshApps()
    }

    suspend fun refreshApps() {
        if (linux) linuxApps.refresh()
    }

    fun uninstall(
        app: LinuxApp,
        removal: AppRemoval,
    ) {
        val sameRemoval = linuxApps.removals.filterValues { it == removal }.keys + app.id
        scope.launch {
            val removed =
                when (removal) {
                    is AppRemoval.Package -> pacman.remove(removal.name, removal.x86)
                    is AppRemoval.Program -> withContext(Dispatchers.IO) { removal.file.delete() }
                    is AppRemoval.Entry -> withContext(Dispatchers.IO) { removal.file.delete() }
                }
            packagesChanged()
            if (!removed) {
                Toast.makeText(context, context.getString(R.string.linux_app_uninstall_failed, app.name), Toast.LENGTH_LONG).show()
                return@launch
            }
            val listed = linuxApps.apps.mapTo(HashSet()) { it.id }
            for (id in sameRemoval - listed) widgets.shortcuts.removeLinux(id)
        }
    }

    private val launchedNames = ConcurrentHashMap<String, String>()

    private val launchedAgents = ConcurrentHashMap<String, Agent>()

    private fun followsTerminalFont(appId: String) =
        when {
            appId == "foot" -> true
            launchedNames.containsKey(appId) -> !terminalFont.hasOwnSize(appId)
            appId.startsWith(TerminalTiles.APP_ID_PREFIX) -> !terminals.hasOwnFont(appId)
            else -> false
        }

    fun terminal(
        command: String?,
        name: String,
        agent: Agent? = null,
        builtIn: Boolean = builtInTerminal,
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            return
        }
        if (builtIn) {
            val runs = agent ?: AGENTS.firstOrNull { it.name == name }
            val window = terminalWindows.add(command, name, runs, terminalFont.sizeOf(command))
            openWindowTask(name, runs, "omarchy://${TerminalWindows.HOST}/${window.id}")
            return
        }
        val slug = if (agent == null || agent.name == name) name else "${agent.bin} $name"
        val appId = "omarchy." + slug.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        launchedNames[appId] = name
        if (agent != null) launchedAgents[appId] = agent
        val args = command?.let { " -e bash -c " + shellQuote(it) }.orEmpty()
        launch("foot --app-id=$appId${terminalFont.optionFor(appId, command)}$args")
    }

    val builtInTerminal get() = style.style[Style.TERMINAL_BUILT_IN] && TerminalLibrary.available

    val linuxWindowShown = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun opensBuiltInTerminal(app: LinuxApp) =
        linux && if (app.exec == OMATERMINAL_COMMAND) TerminalLibrary.available else builtInTerminal && (app.terminal || app.exec == TERMINAL_COMMAND)

    private fun openOmaterminal() = terminal(null, OMATERMINAL_COMMAND, builtIn = TerminalLibrary.available)

    fun open(shortcut: Shortcut) {
        looks.usageKeyOf(shortcut)?.let(usage::record)
        shortcut.linux?.let { pinned -> launch(linuxApps.apps.firstOrNull { it.id == pinned.id } ?: pinned) }
        shortcut.component?.let { c -> androidApps.pinned(c, shortcut.profile)?.let(androidApps::open) ?: androidApps.open(c, shortcut.profile) }
        shortcut.androidShortcut?.let { androidApps.open(it, shortcut.profile) }
        shortcut.owl?.let(::openOwlApp)
        if (shortcut.isStore) openAppStore()
    }

    fun trimMemoryForGame() {
        Thumbnails.clear()
        Parakeet.unloadNow()
        speaker.unloadLocalVoice()
    }

    fun launch(app: LinuxApp) {
        if (app.exec == FILES_COMMAND) return openFiles()
        if (app.exec == EDIT_COMMAND) return edit()
        if (app.exec == VOICE_COMMAND) return openVoice()
        if (app.exec == OMATERMINAL_COMMAND) return openOmaterminal()
        if (app.terminal) return terminal(app.exec, app.name)
        if (app.exec == TERMINAL_COMMAND && builtInTerminal) return terminal(null, app.name)
        // Single-instance apps exit on a second launch, showing nothing. Quickshell apps (App Finder) all share the
        // app_id org.quickshell; their window title is their name.
        windowOf(app)?.let { if (showAgain(it)) return }
        val stamp = launchTracker.launched(app.id)
        pinOutput(app.id, linuxApps.displayOf(app).orientation)
        scope.launch {
            delay(LaunchTracker.OPENING_MS)
            launchTracker.expire(app.id, stamp)
            if (!launchTracker.opening(app.id, hasWindow = false)) pinOutput(app.id, null)
        }
        start(app.exec, keepChildren = true, env = launchEnv(app), watch = LaunchWatch(app.name) { !launchTracker.opening(app.id, hasWindow = false) })
    }

    private fun launchEnv(app: LinuxApp): List<String> =
        (if (linuxApps.displayOf(app).game) GAME_ENV else emptyList()) +
            fexOptionsEnv(linuxApps.displayOf(app), app, fex.installed) +
            hudEnv(app)

    private fun hudEnv(app: LinuxApp): List<String> {
        val display = linuxApps.displayOf(app)
        val shown = linuxApps.statsOf(app)
        val env = statsEnv(proot.rootfs, shown, linuxApps.shadersOf(app))
        val chosen = shown || display.stats != null || display.hudTextSize != null
        if (!chosen || !linuxApps.hud.installed) return env
        return env + linuxApps.hud.start(app.id, display.stats != false, display.hudTextSize)
    }

    val appImages = AppImages(proot.filesDir, proot.home)

    val launchTracker = LaunchTracker()

    private val hungWindows = HungWindows<XdgToplevel>({ programAlerts.hung(it, displayName(it.appId, it.title)) }, programAlerts::recovered)

    private suspend fun watchForHungWindows() =
        snapshotFlow { programAlerts.on && wm.appWindows.isNotEmpty() }.collectLatest { watching ->
            while (watching) {
                hungWindows.check(wm.appWindows) { it.renderer?.showing == true }
                delay(HungWindows.CHECK_EVERY_MS)
            }
            hungWindows.check(emptyList()) { false }
        }

    init {
        scope.launch {
            snapshotFlow { linuxApps.apps.filter { windowOf(it) != null }.map { it.id } }.collect { ids -> ids.forEach(launchTracker::windowSeen) }
        }
        scope.launch { watchForHungWindows() }
        scope.launch { snapshotFlow { portalHost.appearance() }.collect { portal.appearanceChanged() } }
    }

    fun appOf(window: XdgToplevel): LinuxApp? = appOf(window.appId)

    private fun appOf(appId: String): LinuxApp? = linuxApps.apps.ofWindow(appId, launchTracker::lastLaunch)

    fun displayOf(window: XdgToplevel): AppDisplay? = displayOf(window.appId)

    private fun displayOf(appId: String): AppDisplay? =
        appOf(appId)?.let(linuxApps::displayOf) ?: AppDisplay(AppOrientation.LANDSCAPE, fullscreen = false).takeIf { isSteamGameWindow(appId) }

    fun windowOf(app: LinuxApp) = wm.appWindows.firstOrNull { (it.appId.isNotEmpty() && app.matches(it.appId)) || it.title.equals(app.name, ignoreCase = true) }

    fun isOpening(app: LinuxApp) = launchTracker.opening(app.id, windowOf(app) != null)

    private fun showAgain(window: XdgToplevel): Boolean {
        val handle = wm.handleOf(window) ?: return false
        val task =
            context.getSystemService(ActivityManager::class.java).appTasks.firstOrNull {
                runCatching { it.taskInfo?.baseIntent?.data?.lastPathSegment }.getOrNull() == handle
            }
        if (task == null) return wm.reopen(window)
        return runCatching { task.moveToFront() }.isSuccess
    }

    fun displayName(
        appId: String,
        title: String,
    ): String {
        launchedNames[appId]?.let { return it }
        appOf(appId)?.let { return it.name }
        return title.ifEmpty { appId.ifEmpty { context.getString(R.string.home_linux_window) } }
    }

    fun agentOf(
        appId: String,
        name: String?,
    ): Agent? = launchedAgents[appId] ?: AGENTS.firstOrNull { it.name == name }

    fun iconNamed(name: String): ImageBitmap? = linuxApps.apps.firstOrNull { it.name == name }?.let { linuxApps.icon(it.id, mono = false) }

    fun windowIcon(
        window: XdgToplevel,
        label: String,
    ): ImageBitmap? {
        agentOf(window.appId, label)?.let { return iconNamed(it.name) }
        val app = appOf(window.appId.ifEmpty { window.title })
        return app?.let { linuxApps.icon(it.id, mono = false) } ?: iconNamed(label)
    }

    fun openSettings(
        page: SettingsPage = SettingsPage.Settings,
        homePage: Int? = null,
    ) {
        InstantActivity.startInstantly(context, SettingsActivity.intent(context, page, homePage))
    }

    fun openAppStore() = openSettings(SettingsPage.AppStore, widgets.activePage)

    fun openOwlApp(name: String) {
        if (widgets.isApp(name)) InstantActivity.startInstantly(context, OwlAppActivity.intent(context, name))
    }

    fun openVoice() {
        InstantActivity.startInstantly(context, Intent(context, VoiceActivity::class.java))
    }

    val voiceInFront get() = VoiceActivity.front != null || AssistActivity.front != null

    fun voiceAside() = AssistActivity.aside() || VoiceActivity.front?.backInstantly() != null

    fun startForAssist(): Boolean {
        if (!bootstrap.wanted || linuxStopped) {
            openSettings(SettingsPage.Linux)
            return false
        }
        start()
        return true
    }

    fun pickAgents() = openSettings(SettingsPage.Agents)

    fun logIn(agent: Agent) = terminal(agent.command, agent.name, agent)

    fun backToVoice() {
        InstantActivity.startInstantly(context, VoiceActivity.back(context))
    }

    fun editByVoice(spec: WidgetSpec) {
        InstantActivity.startInstantly(context, VoiceActivity.edit(context, spec.file.name))
    }

    fun openFiles(path: String? = null) {
        InstantActivity.startInstantly(context, Intent(context, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_PATH, path))
    }

    fun edit(
        path: String? = null,
        done: String? = null,
    ) {
        InstantActivity.startInstantly(context, EditorActivity.intent(context, path, done))
    }

    fun launch(
        command: String,
        onExit: () -> Unit = {},
    ) = start(command, keepChildren = false, onExit = onExit)

    /** Some apps' commands only start the app and exit. */
    fun launchApp(command: String) {
        val name = linuxApps.apps.firstOrNull { it.exec == command }?.name ?: LogText.command(command)
        start(command, keepChildren = true, watch = LaunchWatch(name) { true })
    }

    private inner class LaunchWatch(
        private val name: String,
        private val windowSeen: () -> Boolean,
    ) {
        private var crashed = false

        fun line(text: String) {
            if (crashed) return
            val problem = ProgramProblem.ofOutput(text) ?: return
            crashed = true
            report { problem }
        }

        fun ended(code: Int) = report { ProgramProblem.ofExit(code, windowSeen()) }

        private fun report(problem: () -> ProgramProblem?) {
            scope.launch { if (linux && !linuxStopped) problem()?.let { programAlerts.report(name, it) } }
        }
    }

    private fun start(
        command: String,
        keepChildren: Boolean,
        env: List<String> = emptyList(),
        watch: LaunchWatch? = null,
        onExit: () -> Unit = {},
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            onExit()
            return
        }
        val name = LogText.command(command)
        Log.i(TAG, "launch: $name")
        thread(name = "guest-launch", isDaemon = true) {
            var lines = 0
            val code =
                runCatching {
                    proot.run(env.joinToString("") { "export ${shellQuote(it)}; " } + "exec $command", keepChildren) {
                        lines++
                        watch?.line(it)
                        if (BuildConfig.DEBUG) Log.i(TAG, "[${command.take(24)}] $it")
                    }
                }.getOrElse { -1 }
            Log.i(TAG, "exited $code: $name, $lines lines of output")
            watch?.ended(code)
            onExit()
        }
    }

    companion object {
        private const val TAG = "runtime"
        private const val SETUP_DONE = "setup_done"
        private const val LINUX_STOPPED = "linux_stopped"
    }
}
