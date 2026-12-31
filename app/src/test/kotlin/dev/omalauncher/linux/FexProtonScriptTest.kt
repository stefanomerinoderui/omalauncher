package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class FexProtonScriptTest {
    @get:Rule val dir = TemporaryFolder()

    private val script = File("src/main/assets/fex/fexproton.sh")
    private val epicParentSrc = File("src/main/assets/fex/epic-parent.c")
    private lateinit var home: File
    private lateinit var tmp: File
    private lateinit var bin: File
    private lateinit var logFile: File
    private lateinit var proc: File

    @Before fun setUp() {
        home = File(dir.root, "home").apply { mkdirs() }
        tmp = File(dir.root, "tmp").apply { mkdirs() }
        bin = File(dir.root, "bin").apply { mkdirs() }
        logFile = File(dir.root, "calls.log")
        proc = File(dir.root, "proc").apply { mkdirs() }
        File(bin, "fexproton").apply {
            writeText("#!/bin/sh\nexec sh '${script.absolutePath}' \"\$@\"\n")
            setExecutable(true)
        }
    }

    private fun start(
        name: String,
        vararg args: String,
        env: Map<String, String> = emptyMap(),
    ): Process {
        val command = File(dir.root, "stand-in.sh").apply { writeText("while :; do sleep 1; done\n") }
        val process = ProcessBuilder(listOf("bash", "-c", "ln -s /proc/\$\$ '${proc.path}/'\$\$; exec -a \"\$0\" sh \"\$@\"", name, command.path) + args).apply { environment().putAll(env) }.start()
        Thread.sleep(200)
        return process
    }

    private fun run(
        vararg args: String,
        env: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val process =
            ProcessBuilder(listOf("sh", script.absolutePath) + args)
                .apply {
                    environment()["HOME"] = home.path
                    environment()["PATH"] = "${bin.path}:${System.getenv("PATH")}"
                    environment()["FEXPROTON_TMPDIR"] = tmp.path
                    environment()["FEXPROTON_PROC"] = proc.path
                    environment()["FEXPROTON_EPIC_PARENT_SRC"] = epicParentSrc.absolutePath
                    environment()["FEXPROTON_DESKTOP_TIMEOUT"] = "2"
                    environment()["FEXPROTON_DESKTOP_CALM_WAIT"] = "1"
                    environment()["FEXPROTON_RETRY_WAIT"] = "1"
                    environment()["FEXPROTON_RETRIES"] = "3"
                    environment()["FEXPROTON_CLOSE_EPIC_DELAY"] = "0"
                    environment().remove("DISPLAY")
                    environment().remove("PROTON_ENABLE_WAYLAND")
                    environment().putAll(env)
                }.redirectErrorStream(true)
                .start()
        val out = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return process.exitValue() to out
    }

    private fun makeFakeProtonTarball(): Pair<File, String> {
        val src = File(dir.root, "tar-src/GE-Proton-Test").apply { mkdirs() }
        File(src, "proton").apply {
            writeText(
                """
                import os, sys
                with open('${logFile.absolutePath}', 'a') as f:
                    f.write(' '.join(sys.argv[1:]) + ' | DISPLAY=' + os.environ.get('DISPLAY', '') + ' WAYLAND=' + os.environ.get('PROTON_ENABLE_WAYLAND', '') + ' PREFIX=' + os.environ.get('STEAM_COMPAT_DATA_PATH', '') + '\n')
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }
        val tar = File(dir.root, "GE-Proton-Test.tar.gz")
        val p = ProcessBuilder("tar", "-czf", tar.absolutePath, "-C", src.parentFile!!.absolutePath, src.name).start()
        assertEquals(0, p.waitFor())
        val sha = MessageDigest.getInstance("SHA-256").digest(tar.readBytes()).joinToString("") { "%02x".format(it) }
        return tar to sha
    }

    @Test fun installVerifiesChecksumWrapsProtonAndRunsProgramsOnXwaylandOrWayland() {
        val (tar, sha) = makeFakeProtonTarball()
        val (badCode, badOut) = run("install", env = mapOf("FEXPROTON_URL" to "file://${tar.absolutePath}", "FEXPROTON_SHA256" to "0".repeat(64)))
        assertEquals(badOut, 1, badCode)
        assertTrue(badOut, "SHA-256 mismatch" in badOut)

        val (okCode, okOut) = run("install", env = mapOf("FEXPROTON_URL" to "file://${tar.absolutePath}", "FEXPROTON_SHA256" to sha))
        assertEquals(okOut, 0, okCode)
        assertTrue(File(home, ".local/share/omalauncher/proton/current/proton.real").isFile)

        val exe = File(dir.root, "Games/test.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        val (runCode, runOut) = run("run", "--prefix", "demo", exe.absolutePath, "--flag")
        assertEquals(runOut, 0, runCode)
        val calls = logFile.readLines()
        assertTrue(calls.joinToString("\n"), calls.any { it.startsWith("run ${exe.absolutePath} --flag | DISPLAY=:0 WAYLAND= PREFIX=") })

        logFile.writeText("")
        val rl = File(dir.root, "rocketleague/Binaries/Win64/Launcher.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        val (wlCode, wlOut) = run("run", "--prefix", "demo", "--wayland", rl.absolutePath)
        assertEquals(wlOut, 0, wlCode)
        assertTrue(logFile.readText(), "-noeac" in logFile.readText())
        assertTrue(logFile.readText(), "WAYLAND=1" in logFile.readText())
    }

    private fun epicProton() = File(home, ".local/share/com.epicgames.eglv2/compat/runtime/GE-Proton11-14").apply { mkdirs() }

    private fun recordingProton(file: File) =
        file.writeText(
            """
            import os, sys
            with open('${logFile.absolutePath}', 'a') as f:
                f.write(' '.join(sys.argv[1:]) + ' | WAYLAND=' + os.environ.get('PROTON_ENABLE_WAYLAND', '') + '\n')
            """.trimIndent() + "\n",
        )

    @Test fun epicsProtonAndAHandMadeWrapperStayAsTheyAre() {
        val proton = epicProton()
        val wrapper = File(proton, "proton").apply { writeText("#!/bin/sh\necho mine\n") }
        recordingProton(File(proton, "proton.real"))
        val exe = File(dir.root, "tool.exe").apply { writeText("MZ") }

        val (code, out) = run("run", exe.path)
        assertEquals(out, 0, code)
        assertTrue(logFile.readText(), logFile.readLines().any { it.startsWith("run ${exe.path}") })
        assertEquals("#!/bin/sh\necho mine\n", wrapper.readText())
        assertEquals(setOf("proton", "proton.real"), proton.list()!!.toSet())

        val untouched = File(proton.parentFile, "GE-Proton9").apply { mkdirs() }
        recordingProton(File(untouched, "proton"))
        proton.deleteRecursively()
        assertEquals(0, run("run", exe.path).first)
        assertEquals(listOf("proton"), untouched.list()!!.toList())
    }

    @Test fun wrapKeepsAHandMadeScriptAndTakesProtonsNewVersion() {
        val proton = epicProton()
        val script = File(proton, "proton").apply { writeText("#!/bin/sh\necho mine\n") }
        assertEquals(1, run("wrap", proton.path).first)
        assertEquals("#!/bin/sh\necho mine\n", script.readText())

        File(proton, "proton.real").writeText("old proton\n")
        assertEquals(0, run("wrap", proton.path).first)
        assertEquals("#!/bin/sh\necho mine\n", File(proton, "proton.before-fexproton").readText())
        assertTrue("_proton-hook" in script.readText())
        assertEquals("old proton\n", File(proton, "proton.real").readText())

        script.writeText("#!/usr/bin/env python3\nnew\n")
        assertEquals(0, run("wrap", proton.path).first)
        assertEquals("#!/usr/bin/env python3\nnew\n", File(proton, "proton.real").readText())
    }

    @Test fun theWaylandFlagCountsForOneLaunch() {
        val proton = epicProton()
        recordingProton(File(proton, "proton"))
        assertEquals(0, run("wrap", proton.path).first)
        val launch = { ProcessBuilder("sh", script.absolutePath, "_proton-hook", proton.path, "waitforexitandrun", "/x/game.exe").apply { environment().putAll(mapOf("HOME" to home.path, "FEXPROTON_TMPDIR" to tmp.path, "FEXPROTON_PROC" to proc.path, "FEXPROTON_DESKTOP_TIMEOUT" to "1", "STEAM_COMPAT_DATA_PATH" to "${home.path}/pre")) }.start().waitFor() }
        File(tmp, "proton-wayland-next").createNewFile()
        launch()
        launch()
        assertEquals(listOf("run /x/game.exe | WAYLAND=1", "run /x/game.exe | WAYLAND="), logFile.readLines().filter { it.startsWith("run ") })
    }

    @Test fun gamesStartedFromEpicShareTheirLargeDllsToo() {
        val proton = epicProton()
        File(proton, "proton").writeText("import os, sys\nopen('${logFile.path}', 'a').write(sys.argv[1] + ' ' + os.environ.get('LD_PRELOAD', '') + ' ' + os.environ.get('PESHARE_DIR', '') + '\\n')\n")
        assertEquals(0, run("wrap", proton.path).first)
        val libraries = File(home, ".fex-emu/peshare")
        for (name in listOf("lib", "lib32")) File(libraries, name).apply { mkdirs() }.resolve("libpeshare.so").createNewFile()
        val launch = { env: Map<String, String> ->
            logFile.writeText("")
            run("_proton-hook", proton.path, "waitforexitandrun", "/games/PlayGTAV.exe", env = env + mapOf("STEAM_COMPAT_DATA_PATH" to "${home.path}/pre", "FEXPROTON_PESHARE_SRC" to "/none"))
            logFile.readLines().single { it.startsWith("run ") }
        }
        val preload = "${libraries.path}/\$LIB/libpeshare.so"
        assertEquals("run $preload ${libraries.path}/copies", launch(emptyMap()))
        assertEquals("run  ", launch(mapOf("PESHARE" to "0")))
        assertEquals("run $preload ", launch(mapOf("LD_PRELOAD" to preload)))
    }

    @Test fun desktopAutostartWritesAndRemovesItsEntry() {
        val (onCode, onOut) = run("desktop", "--prefix", "Sugar", "--wayland", "--autostart", "on")
        assertEquals(onOut, 0, onCode)
        val entry = File(home, ".config/autostart/fexproton-desktop-Sugar.desktop")
        assertTrue(entry.isFile)
        assertEquals(listOf("fexproton desktop --prefix Sugar --wayland"), autostartCommands(entry.parentFile!!))

        val (offCode, offOut) = run("desktop", "--prefix", "Sugar", "--autostart", "off")
        assertEquals(offOut, 0, offCode)
        assertFalse(entry.exists())
    }

    @Test fun rockstarSetsStringServicesPipeTimeoutAndCompilesEpicParent() {
        val (tar, sha) = makeFakeProtonTarball()
        assertEquals(0, run("install", env = mapOf("FEXPROTON_URL" to "file://${tar.absolutePath}", "FEXPROTON_SHA256" to sha)).first)

        val pfx = File(home, ".local/share/omalauncher/proton/prefixes/gtav/pfx").apply { mkdirs() }
        val reg = File(pfx, "system.reg").apply {
            writeText("[System\\\\CurrentControlSet\\\\Control]\n\"ServicesPipeTimeout\"=dword:0002bf20\n")
        }
        val (code, out) = run("rockstar", "--prefix", "gtav")
        assertEquals(out, 0, code)
        assertTrue(reg.readText(), "\"ServicesPipeTimeout\"=\"180000\"" in reg.readText())
        assertFalse(reg.readText(), "dword:0002bf20" in reg.readText())

        val parentExe = File(home, ".fex-emu/epic-parent/EpicGamesLauncher.exe")
        assertTrue("EpicGamesLauncher.exe compiled by mingw", isWindowsExe(parentExe))

        logFile.writeText("")
        val gta = File(dir.root, "GTAV/PlayGTAV.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        val (runCode, runOut) = run("run", "--prefix", "gtav", gta.absolutePath, "-nobattleye")
        assertEquals(runOut, 0, runCode)
        assertTrue(logFile.readText(), "run ${parentExe.absolutePath} Z:${gta.absolutePath.replace('/', '\\')} -nobattleye" in logFile.readText())
    }

    @Test fun aNewPrefixIsCreatedByProton() {
        val proton = File(epicProton(), "proton")
        proton.writeText(
            """
            import os, sys
            pfx = os.environ['STEAM_COMPAT_DATA_PATH'] + '/pfx'
            os.makedirs(pfx)
            open(pfx + '/system.reg', 'w').write('WINE REGISTRY Version 2\n')
            open(pfx + '/creation_sync_guard', 'w')
            """.trimIndent() + "\n",
        )
        val (code, out) = run("rockstar", "--prefix", "new")
        assertEquals(out, 0, code)
        val registry = File(home, ".local/share/omalauncher/proton/prefixes/new/pfx/system.reg").readText()
        assertTrue(registry, registry.startsWith("WINE REGISTRY Version 2\n"))
        assertTrue(registry, "\"ServicesPipeTimeout\"=\"180000\"" in registry)

        proton.writeText("import sys\nsys.exit(1)\n")
        assertEquals(1, run("rockstar", "--prefix", "broken").first)
        assertFalse(File(home, ".local/share/omalauncher/proton/prefixes/broken/pfx/system.reg").exists())
    }

    @Test fun aRunningPrefixGetsTheTimeoutThroughWineAndAStoppedOneInItsRegistryFile() {
        val proton = epicProton()
        recordingProton(File(proton, "proton"))
        val registry = File(home, "pre/pfx/system.reg").apply {
            parentFile!!.mkdirs()
            writeText("WINE REGISTRY Version 2\n")
        }
        File(registry.parentFile, "creation_sync_guard").createNewFile()
        val wineserver = File(proton, "files/bin/wineserver").apply {
            parentFile!!.mkdirs()
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
        }
        assertEquals(0, run("rockstar", "--prefix", "${home.path}/pre").first)
        assertEquals("WINE REGISTRY Version 2\n", registry.readText())
        assertTrue(logFile.readText(), "runinprefix reg.exe add HKLM\\System\\CurrentControlSet\\Control /v ServicesPipeTimeout /t REG_SZ /d 180000 /f" in logFile.readText())

        wineserver.writeText("#!/bin/sh\nexit 1\n")
        logFile.writeText("")
        assertEquals(0, run("rockstar", "--prefix", "${home.path}/pre").first)
        assertTrue(registry.readText(), "\"ServicesPipeTimeout\"=\"180000\"" in registry.readText())
        assertEquals("", logFile.readText())
    }

    @Test fun cleanRemovesStaleLocksAndRetriesUntilGameAppears() {
        val stale = File(tmp, ".proton-desktop-old.lock").apply { mkdirs() }
        File(stale, "pid").writeText("999999")

        val counter = File(dir.root, "attempts")
        val retryScript =
            File(dir.root, "retry-launch.sh").apply {
                writeText(
                    """
                    #!/bin/sh
                    n=$(($(cat '${counter.absolutePath}' 2>/dev/null || echo 0) + 1))
                    echo "${'$'}n" > '${counter.absolutePath}'
                    if [ "${'$'}n" -ge 2 ]; then
                      bash -c 'exec -a FakeGameForCleanTest sleep 5' </dev/null >/dev/null 2>&1 &
                      ln -s "/proc/${'$'}!" "${proc.absolutePath}/${'$'}!"
                    fi
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
        val (code, out) = run("clean", "--wait-for", "FakeGameForCleanTest", "--", retryScript.absolutePath)
        assertEquals(out, 0, code)
        assertFalse(stale.exists())
        assertEquals("2", counter.readText().trim())
    }

    @Test fun prewarmForTheOtherDisplayRestartsAnIdleDesktopButNotUnderAGame() {
        val proton = epicProton()
        recordingProton(File(proton, "proton"))
        val prefix = File(home, "pre").apply { File(this, "pfx").mkdirs() }
        File(prefix, "pfx/creation_sync_guard").createNewFile()
        val env = mapOf("STEAM_COMPAT_DATA_PATH" to prefix.path)
        val desktop = start("C:\\windows\\system32\\explorer.exe", "/desktop", env = env)
        val game = start("RocketLeague.exe", env = env)
        val mode = File(tmp, "proton-mode-pre").apply { writeText("x11\n") }
        val killed = File(dir.root, "killed")
        File(proton, "files/bin/wineserver").apply {
            parentFile!!.mkdirs()
            writeText("#!/bin/sh\n[ \"\$1\" != -k ] || { touch '${killed.path}'; for p in '${proc.path}'/*; do kill \"\${p##*/}\"; done; }\n[ \"\$1\" != -k0 ]\n")
            setExecutable(true)
        }
        try {
            assertEquals(0, run("desktop", "--prefix", prefix.path, "--wayland").first)
            assertFalse(killed.exists())
            assertEquals("x11", mode.readText().trim())

            game.destroyForcibly().waitFor()
            assertEquals(0, run("desktop", "--prefix", prefix.path, "--wayland").first)
            assertTrue(killed.exists())
            assertEquals("wayland", mode.readText().trim())
            assertTrue(logFile.readText(), "runinprefix explorer.exe /desktop | WAYLAND=1" in logFile.readText())
        } finally {
            desktop.destroyForcibly()
            game.destroyForcibly()
        }
    }

    @Test fun theScansOwnProcessIsNoRunningGame() {
        val prefix = File(home, "pre").apply { mkdirs() }
        val env = mapOf("STEAM_COMPAT_DATA_PATH" to prefix.path)
        val stale = start("proton", "waitforexitandrun", "/games/Game.exe", env = env)
        val python = File(bin, "python3")
        python.writeText("#!/bin/bash\nln -sfn /proc/$$ '${proc.path}/'$$\nexec /usr/bin/python3 \"$@\"\n")
        python.setExecutable(true)
        try {
            val (code, out) = run("clean", env = env)
            assertEquals(out, 0, code)
            assertTrue("a launch without a game", stale.waitFor(5, TimeUnit.SECONDS))
        } finally {
            stale.destroyForcibly()
        }
    }

    @Test fun cleanEndsOnlyLaunchesWhosePrefixHasNoGame() {
        val gta = mapOf("STEAM_COMPAT_DATA_PATH" to "/prefixes/gta")
        val rocket = mapOf("STEAM_COMPAT_DATA_PATH" to "/prefixes/rocket")
        val launch = arrayOf("waitforexitandrun", "/games/Game.exe")
        val playing = start("proton", *launch, env = gta)
        val stale = start("proton", *launch, env = rocket)
        val rest =
            listOf(
                start("Z:\\games\\GTA5.exe", env = gta),
                start("C:\\windows\\system32\\explorer.exe", "/desktop", env = rocket),
                start("c:\\windows\\system32\\steam.exe", "/games/Game.exe", env = rocket),
            )
        try {
            val (code, out) = run("clean")
            assertEquals(out, 0, code)
            assertTrue("a launch without a game", stale.waitFor(5, TimeUnit.SECONDS))
            assertTrue("the launch of the running game", playing.isAlive)
            assertTrue("other processes", rest.all { it.isAlive })
        } finally {
            (rest + playing + stale).forEach { it.destroyForcibly() }
        }
    }

    @Test fun epicClosesOnceTheGamesOwnWindowIsOpenAndNotForItsLauncher() {
        val proton = epicProton()
        File(proton, "proton").writeText("import sys, time\nif sys.argv[1] == 'run': time.sleep(12)\n")
        val prefix = File(home, "pre")
        val env = mapOf("STEAM_COMPAT_DATA_PATH" to prefix.path)
        val windows = File(dir.root, "windows.json").apply { writeText("[]") }
        File(bin, "omalauncher").apply {
            writeText("#!/bin/sh\ncat '${windows.path}'\n")
            setExecutable(true)
        }
        val epic = start("epic-games-launcher")
        val launcher = start("C:\\Rockstar\\Launcher.exe", env = env)
        val launcherPid = proc.list()!!.map { it.toInt() }.max()
        val game = start("Z:\\games\\GTA5.exe", env = env)
        val gamePid = proc.list()!!.map { it.toInt() }.max()
        assertEquals(0, run("close-epic", "on").first)
        val launch =
            ProcessBuilder("sh", script.absolutePath, "_proton-hook", proton.path, "run", "/games/PlayGTAV.exe")
                .apply { environment().putAll(env + mapOf("HOME" to home.path, "PATH" to "${bin.path}:${System.getenv("PATH")}", "FEXPROTON_TMPDIR" to tmp.path, "FEXPROTON_PROC" to proc.path, "FEXPROTON_DESKTOP_TIMEOUT" to "0", "FEXPROTON_WINDOW_CHECK_WAIT" to "1", "FEXPROTON_CLOSE_EPIC_DELAY" to "0")) }
                .start()
        try {
            windows.writeText("""[{"pid":$launcherPid,"app":"launcher.exe","title":"Rockstar"}]""")
            assertFalse("Epic with only the launcher's window", epic.waitFor(4, TimeUnit.SECONDS))
            windows.writeText("""[{"pid":$launcherPid},{"pid": $gamePid,"app":"gta5.exe"}]""")
            assertTrue("Epic after the game's window", epic.waitFor(6, TimeUnit.SECONDS))
        } finally {
            listOf(epic, launcher, game, launch).forEach { it.destroyForcibly() }
        }
    }

    @Test fun closeEpicStopsEpicAndWebkitHelpersWithoutTouchingOtherProcesses() {
        val epic = start("epic-games-launcher")
        val webkit = start("/root/.fex-emu/native/webkit/WebKitWebProcess")
        val outside = ProcessBuilder("bash", "-c", "exec -a epic-games-launcher sleep 30").start()
        val game = start("RocketLeague.exe")
        try {
            Thread.sleep(200)
            val (code, out) = run("close-epic")
            assertEquals(out, 0, code)
            assertTrue(epic.waitFor(5, TimeUnit.SECONDS))
            assertTrue(webkit.waitFor(5, TimeUnit.SECONDS))
            assertTrue(game.isAlive)
            assertTrue("a process outside the test", outside.isAlive)
        } finally {
            epic.destroyForcibly()
            webkit.destroyForcibly()
            game.destroyForcibly()
            outside.destroyForcibly()
        }
    }
}
