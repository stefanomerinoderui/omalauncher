package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class FexSteamScriptTest {
    @get:Rule val dir = TemporaryFolder()

    private val script = File("src/main/assets/fex/fexsteam.sh")
    private val lsofWrapper = File("src/main/assets/lsof-shim.sh")
    private val lsofSource = File("src/main/assets/lsof-shim.c")
    private lateinit var home: File
    private lateinit var rootfs: File
    private lateinit var system: File
    private lateinit var lsofBin: File

    @Before fun setUp() {
        home = File(dir.root, "home")
        rootfs = File(home, ".fex-emu/RootFS/Test")
        system = File(dir.root, "system")
        lsofBin = File(dir.root, "lib/lsof")
        File(home, ".fex-emu").mkdirs()
        File(home, ".fex-emu/Config.json").writeText("""{"Config": {"RootFS": "Test"}}""")
        executable(File(dir.root, "bin/FEX"), "#!/bin/sh\necho \"run \$*\"\nenv\n")
    }

    private fun executable(
        file: File,
        text: String,
    ) {
        file.parentFile!!.mkdirs()
        file.writeText(text)
        file.setExecutable(true)
    }

    private fun installSteamInRootfs() {
        executable(File(rootfs, "usr/bin/steam"), "#!/bin/sh\n")
        File(rootfs, "usr/lib/steam").mkdirs()
        executable(File(rootfs, "usr/bin/lsof"), "x86-lsof-binary")
    }

    private class Run(
        val code: Int,
        val out: String,
    ) {
        val env = out.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private fun run(
        vararg args: String,
        env: Map<String, String> = emptyMap(),
    ): Run {
        val process =
            ProcessBuilder(listOf("sh", script.absolutePath) + args)
                .apply {
                    environment()["HOME"] = home.path
                    environment()["PATH"] = "${File(dir.root, "bin").path}:${System.getenv("PATH")}"
                    environment()["FEXSTEAM_SYSTEM"] = system.path
                    environment()["FEXSTEAM_LSOF_WRAPPER"] = lsofWrapper.absolutePath
                    environment()["LSOF_SHIM_SRC"] = lsofSource.absolutePath
                    environment()["LSOF_SHIM_BIN"] = lsofBin.absolutePath
                    environment()["WAYLAND_DISPLAY"] = "wayland-0"
                    environment()["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
                    for (name in listOf("FEX_THUNKCONFIG", "VK_DRIVER_FILES", "VK_ICD_FILENAMES")) environment().remove(name)
                    environment().putAll(env)
                }.redirectErrorStream(true)
                .start()
        val out = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return Run(process.exitValue(), out)
    }

    @Test fun asksToInstallWhenSteamIsMissing() {
        val r = run()
        assertEquals(1, r.code)
        assertTrue(r.out, "fexsteam install" in r.out)
    }

    @Test fun preparesTheStandInShimsLsofAndStartsSteamOnVulkanOrCpu() {
        installSteamInRootfs()
        val panvk = GpuDrivers.of(GpuKind.MALI).icdPath
        val gpu = run("steam://open/games", env = mapOf("VK_DRIVER_FILES" to panvk, "LIBGL_KOPPER_DRI2" to "true"))
        assertEquals(gpu.out, 0, gpu.code)
        assertTrue(gpu.out, gpu.out.startsWith("run /bin/sh /usr/bin/steam -no-cef-sandbox -cef-disable-hang-timeouts -cef-force-gpu -cef-use-vulkan steam://open/games\n"))
        assertEquals(":0", gpu.env["DISPLAY"])
        assertEquals("2", gpu.env["SDL_VIDEO_X11_SCALING_FACTOR"])
        assertEquals("zink", gpu.env["GALLIUM_DRIVER"])
        assertFalse("WAYLAND_DISPLAY" in gpu.env)
        assertFalse("MESA_LOADER_DRIVER_OVERRIDE" in gpu.env)
        assertEquals("true", gpu.env["LIBGL_KOPPER_DRI2"])
        assertTrue("\"Vulkan\":1" in File(gpu.env.getValue("FEX_THUNKCONFIG")).readText())

        assertEquals(File(rootfs, "usr/lib/steam").toPath(), Files.readSymbolicLink(File(system, "usr/lib/steam").toPath()))
        assertEquals("x86-lsof-binary", File(rootfs, "usr/bin/lsof.real").readText())
        assertTrue(File(rootfs, "usr/bin/lsof").readBytes().contentEquals(lsofBin.readBytes()))
        assertTrue(File(home, ".local/share/applications/steam.desktop").isFile)

        val idShim = File(home, ".fex-emu/shim/id")
        assertEquals("1000\n", ProcessBuilder(idShim.path, "-u").start().inputStream.bufferedReader().readText())

        File(home, ".fex-emu/steam-gpu").writeText("off\n")
        val cpu = run(env = mapOf("VK_DRIVER_FILES" to panvk))
        assertEquals(cpu.out, 0, cpu.code)
        assertTrue(cpu.out, "-cef-disable-gpu" in cpu.out)
        assertEquals("llvmpipe", cpu.env["GALLIUM_DRIVER"])
        assertEquals("1", cpu.env["LIBGL_ALWAYS_SOFTWARE"])
        assertFalse("VK_DRIVER_FILES" in cpu.env)
    }

    @Test fun replacingAnEarlierNativeLsofKeepsSteamsOriginal() {
        installSteamInRootfs()
        val lsof = File(rootfs, "usr/bin/lsof")
        val original = File(rootfs, "usr/bin/lsof.real").apply { writeText("original") }
        val aarch64 = ByteArray(64).apply { this[18] = 183.toByte() }
        lsof.writeBytes(aarch64)
        assertEquals(0, run().code)
        assertEquals("original", original.readText())
        assertTrue(lsof.readBytes().contentEquals(lsofBin.readBytes()))

        lsof.appendBytes(ByteArray(8))
        assertEquals(0, run().code)
        assertEquals("original", original.readText())

        lsof.writeText("a newer x86 lsof from a package update")
        assertEquals(0, run().code)
        assertEquals("a newer x86 lsof from a package update", original.readText())
    }

    @Test fun containerStandInLinksMissingRuntimeLibrariesAndAddsWebhelperFlags() {
        installSteamInRootfs()
        File(system, "usr/local/share/omalauncher").mkdirs()
        File(system, "usr/local/share/omalauncher/fex-version").writeText("abc\n0006-robust-list-relink-thunks.patch\n")
        run()

        val runtime = File(home, ".local/share/Steam/steamrt64/pv-runtime/steam-runtime-steamrt/steamrt3c_platform_1/files/lib/x86_64-linux-gnu").apply { mkdirs() }
        File(runtime, "libgtk-x11-2.0.so.0.2400.33").writeText("runtime-gtk2")
        File(runtime, "libGL.so.1.7.0").writeText("runtime-gl")
        File(rootfs, "usr/lib").mkdirs()
        File(rootfs, "usr/lib/libGL.so.1").writeText("rootfs-gl")

        val fakeWebhelper = File(dir.root, "steamwebhelper.sh").apply {
            writeText("#!/bin/bash\nprintf '%s\\n' \"\$@\"\necho \"LD_LIBRARY_PATH=\$LD_LIBRARY_PATH\"\necho \"LD_PRELOAD=\${LD_PRELOAD:-}\"\n")
            setExecutable(true)
        }
        val entry = File(home, ".fex-emu/steam-runtime-direct/_v2-entry-point")
        val p =
            ProcessBuilder(entry.path, "--verbose", "--", "bash", fakeWebhelper.path, "--disable-features=Foo")
                .apply {
                    environment()["HOME"] = home.path
                    environment()["FEXSTEAM_SYSTEM"] = system.path
                    environment()["GALLIUM_DRIVER"] = "zink"
                }.redirectErrorStream(true)
                .start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        assertEquals(out, 0, p.exitValue())
        assertTrue(out, "--disable-features=Foo,UseDMSAAForTiles" in out)
        assertTrue(out, "--no-zygote" in out)
        assertTrue(out, "--disable-angle-features=supportsDepthStencilResolve" in out)
        assertTrue(out, "--gpu-rasterization-msaa-sample-count=0" in out)
        assertTrue(out, "LD_PRELOAD=\n" in out)
        assertTrue(File(home, ".fex-emu/steam-runtime-direct/lib/libgtk-x11-2.0.so.0").exists())
        assertFalse(File(home, ".fex-emu/steam-runtime-direct/lib/libGL.so.1").exists())
    }

    @Test fun setsRelaxedTsoDefaultsAndSkipsRewritingUnchangedShims() {
        installSteamInRootfs()
        val defaults = run()
        assertEquals(defaults.out, 0, defaults.code)
        assertEquals("0", defaults.env["FEX_VECTORTSOENABLED"])
        assertEquals("0", defaults.env["FEX_MEMCPYSETTSOENABLED"])
        assertEquals("1", defaults.env["FEX_HALFBARRIERTSOENABLED"])

        val container = File(home, ".fex-emu/steam-runtime-direct/srt-client-container")
        val idShim = File(home, ".fex-emu/shim/id")
        val thunks = File(defaults.env.getValue("FEX_THUNKCONFIG"))
        for (file in listOf(container, idShim, thunks)) assertTrue(file.setLastModified(1_000_000_000_000L))

        val overridden =
            run(
                env =
                    mapOf(
                        "FEX_VECTORTSOENABLED" to "1",
                        "FEX_MEMCPYSETTSOENABLED" to "1",
                        "FEX_HALFBARRIERTSOENABLED" to "0",
                    ),
            )
        assertEquals(overridden.out, 0, overridden.code)
        assertEquals("1", overridden.env["FEX_VECTORTSOENABLED"])
        assertEquals("1", overridden.env["FEX_MEMCPYSETTSOENABLED"])
        assertEquals("0", overridden.env["FEX_HALFBARRIERTSOENABLED"])
        for (file in listOf(container, idShim, thunks)) assertEquals(1_000_000_000_000L, file.lastModified())
    }
}
