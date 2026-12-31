package dev.omalauncher.linux

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

class FexWebKitScriptTest {
    private val script = File("src/main/assets/fex/fexwebkit.sh")
    private lateinit var dir: File
    private lateinit var rootfs: File
    private lateinit var system: File

    @Before fun setUp() {
        dir = createTempDirectory("fexwebkit").toFile().canonicalFile
        rootfs = File(dir, "home/.fex-emu/RootFS/Test")
        system = File(dir, "system")
        File(dir, "home/.fex-emu").mkdirs()
        File(dir, "home/.fex-emu/Config.json").writeText("""{"Config": {"RootFS": "Test"}}""")
        executable(File(dir, "bin/FEX"), "#!/bin/sh\necho \"run \$*\"\nenv\n")
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun executable(
        file: File,
        text: String,
    ) {
        file.parentFile!!.mkdirs()
        file.writeText(text)
        file.setExecutable(true)
    }

    private fun installWebKit(
        root: File,
        version: String,
        arch: String,
    ) {
        File(root, "var/lib/pacman/local").deleteRecursively()
        File(root, "var/lib/pacman/local/webkit2gtk-4.1-$version").mkdirs()
        for (name in HELPERS) executable(File(root, "usr/lib/webkit2gtk-4.1/$name"), "$arch $version")
    }

    private fun helper(name: String) = File(rootfs, "usr/lib/webkit2gtk-4.1/$name")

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
        val p =
            ProcessBuilder(listOf("sh", script.absolutePath) + args)
                .apply {
                    environment()["HOME"] = File(dir, "home").path
                    environment()["PATH"] = "${File(dir, "bin").path}:${System.getenv("PATH")}"
                    environment()["FEXWEBKIT_SYSTEM"] = system.path
                    environment()["GDK_GL"] = "disable"
                    environment()["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
                    for (name in listOf("FEX_THUNKCONFIG", "FEXWEBKIT_GL", "VK_DRIVER_FILES", "VK_ICD_FILENAMES")) environment().remove(name)
                    environment().putAll(env)
                }.redirectErrorStream(true)
                .start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        return Run(p.exitValue(), out)
    }

    @Test fun sameVersionRunsTheNativeHelpers() {
        installWebKit(rootfs, "2.54.5-2.1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        val r = run("epic-games-launcher", "--flag")
        assertEquals(r.out, 0, r.code)
        assertTrue(r.out, r.out.startsWith("run /usr/bin/epic-games-launcher --flag\n"))
        assertEquals("llvmpipe", r.env["WEBKIT_NATIVE_GL"])
        assertEquals("1", r.env["WEBKIT_DMABUF_RENDERER_FORCE_SHM"])
        assertFalse("GDK_GL" in r.env)
        assertFalse("MESA_LOADER_DRIVER_OVERRIDE" in r.env)
        assertTrue("\"WaylandClient\":0" in File(r.env.getValue("FEX_THUNKCONFIG")).readText())
        for (name in HELPERS) {
            assertTrue(helper(name).canExecute())
            assertTrue(helper(name).readText().startsWith("#!/bin/sh"))
            assertEquals("x86 2.54.5-2.1", helper("$name.x86").readText())
            assertEquals("arm 2.54.5-1", File(dir, "home/.fex-emu/native/webkit/$name").readText())
        }
    }

    @Test fun theHookStartsTheNativeHelperOfItsName() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        for (name in HELPERS) executable(File(system, "usr/lib/webkit2gtk-4.1/$name"), "#!/bin/sh\necho \"$name \$* \$GALLIUM_DRIVER\"\n")
        run("app")
        val p = ProcessBuilder(helper("WebKitNetworkProcess").path, "4", "58").apply { environment()["WEBKIT_NATIVE_GL"] = "llvmpipe" }.start()
        assertEquals("WebKitNetworkProcess 4 58 llvmpipe\n", p.inputStream.bufferedReader().readText())
    }

    @Test fun pagesAreDrawnOnTheGpuOnlyWithPanVk() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        val panvk = GpuDrivers.of(GpuKind.MALI).icdPath

        fun gl(vararg env: Pair<String, String>) = run("app", env = mapOf(*env)).env["WEBKIT_NATIVE_GL"]
        assertEquals("gpu", gl("VK_DRIVER_FILES" to panvk))
        assertEquals("gpu", gl("VK_ICD_FILENAMES" to panvk))
        assertEquals("llvmpipe", gl("VK_DRIVER_FILES" to GpuDrivers.of(GpuKind.TURNIP).icdPath))
        assertEquals("llvmpipe", gl("VK_DRIVER_FILES" to panvk, "FEXWEBKIT_GL" to "llvmpipe"))
    }

    @Test fun onlyTheNativeHelpersGetTheGpuDriversWorkaround() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        for (name in HELPERS) executable(File(system, "usr/lib/webkit2gtk-4.1/$name"), "#!/bin/sh\necho \"\$GALLIUM_DRIVER \$PANVK_DEBUG\"\n")
        val r = run("app", env = mapOf("FEXWEBKIT_GL" to "gpu"))
        assertEquals("gpu", r.env["WEBKIT_NATIVE_GL"])
        assertFalse("PANVK_DEBUG" in r.env)

        fun panvkDebug(debug: String?) =
            ProcessBuilder(helper("WebKitWebProcess").path)
                .apply {
                    environment()["WEBKIT_NATIVE_GL"] = "gpu"
                    environment().remove("PANVK_DEBUG")
                    if (debug != null) environment()["PANVK_DEBUG"] = debug
                }.start()
                .inputStream
                .bufferedReader()
                .readText()
        assertEquals("zink force_simultaneous\n", panvkDebug(null))
        assertEquals("zink startup,force_simultaneous\n", panvkDebug("startup"))
    }

    @Test fun theHookStartsTheX86HelperWithoutFexwebkit() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        for (name in HELPERS) executable(File(rootfs, "usr/lib/webkit2gtk-4.1/$name"), "\u007fELF")
        executable(helper("WebKitWebProcess"), "#!/bin/sh\necho old-hook\n")
        executable(helper("WebKitWebProcess.x86"), "\u007fELF")
        run("app")
        executable(helper("WebKitWebProcess.x86"), "#!/bin/sh\necho \"x86 \$*\"\n")
        val p = ProcessBuilder(helper("WebKitWebProcess").path, "4").apply { environment().remove("WEBKIT_NATIVE_GL") }.start()
        assertEquals("x86 4\n", p.inputStream.bufferedReader().readText())
    }

    @Test fun anUpdateOnBothSidesIsPickedUp() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        run("app")
        installWebKit(rootfs, "2.56.0-1", "x86")
        installWebKit(system, "2.56.0-1", "arm")
        run("app")
        for (name in HELPERS) {
            assertTrue(helper(name).readText().startsWith("#!/bin/sh"))
            assertEquals("x86 2.56.0-1", helper("$name.x86").readText())
            assertEquals("arm 2.56.0-1", File(dir, "home/.fex-emu/native/webkit/$name").readText())
        }
    }

    @Test fun differentVersionsUseTheX86Helpers() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        run("app")
        installWebKit(system, "2.56.0-1", "arm")
        val r = run("app", env = mapOf("WEBKIT_NATIVE_GL" to "llvmpipe"))
        assertEquals(r.out, 0, r.code)
        assertTrue(r.out, "x86_64 has 2.54.5, this system has 2.56.0" in r.out)
        assertEquals("1", r.env["WEBKIT_DISABLE_COMPOSITING_MODE"])
        assertFalse("WEBKIT_NATIVE_GL" in r.env)
    }

    @Test fun keepsAThunkConfigThatIsSet() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        assertEquals("/mine.json", run("app", env = mapOf("FEX_THUNKCONFIG" to "/mine.json")).env["FEX_THUNKCONFIG"])
    }

    @Test fun setsRelaxedTsoDefaultsAndPreservesOverrides() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        val defaults = run("app")
        assertEquals("0", defaults.env["FEX_VECTORTSOENABLED"])
        assertEquals("0", defaults.env["FEX_MEMCPYSETTSOENABLED"])
        assertEquals("1", defaults.env["FEX_HALFBARRIERTSOENABLED"])

        val overridden =
            run(
                "app",
                env =
                    mapOf(
                        "FEX_VECTORTSOENABLED" to "1",
                        "FEX_MEMCPYSETTSOENABLED" to "1",
                        "FEX_HALFBARRIERTSOENABLED" to "0",
                    ),
            )
        assertEquals("1", overridden.env["FEX_VECTORTSOENABLED"])
        assertEquals("1", overridden.env["FEX_MEMCPYSETTSOENABLED"])
        assertEquals("0", overridden.env["FEX_HALFBARRIERTSOENABLED"])
    }

    @Test fun skipsRewritingUnchangedHooksAndRestoresFastLaneForNativeHelpers() {
        installWebKit(rootfs, "2.54.5-1", "x86")
        installWebKit(system, "2.54.5-1", "arm")
        for (name in HELPERS) executable(File(system, "usr/lib/webkit2gtk-4.1/$name"), "#!/bin/sh\necho \"LD_PRELOAD=\${LD_PRELOAD:-}\"\n")
        val fakeFastPath = File(dir, "libfastpath.so").apply { writeText("so") }

        assertEquals(0, run("app").code)
        val hookFile = helper("WebKitWebProcess")
        assertTrue(hookFile.setLastModified(1_000_000_000_000L))
        val mtimeBefore = hookFile.lastModified()
        assertEquals(0, run("app").code)
        assertEquals(mtimeBefore, hookFile.lastModified())

        fun runHelper(vararg extraEnv: Pair<String, String>) =
            ProcessBuilder(hookFile.path)
                .apply {
                    environment()["WEBKIT_NATIVE_GL"] = "llvmpipe"
                    environment()["FEXWEBKIT_FASTPATH"] = fakeFastPath.path
                    environment().remove("LD_PRELOAD")
                    environment().remove("PROOT_FASTPATH")
                    for ((k, v) in extraEnv) environment()[k] = v
                }.start()
                .inputStream
                .bufferedReader()
                .readText()

        assertEquals("LD_PRELOAD=${fakeFastPath.path}\n", runHelper())
        assertEquals("LD_PRELOAD=\n", runHelper("PROOT_FASTPATH" to "off"))
        assertEquals("LD_PRELOAD=${fakeFastPath.path}:/other.so\n", runHelper("LD_PRELOAD" to "/other.so"))
    }

    @Test fun saysWhatIsMissing() {
        assertEquals(2, run().code)
        val r = run("app")
        assertEquals(1, r.code)
        assertTrue(r.out, "fexpacman -S webkit2gtk-4.1" in r.out)
    }

    private companion object {
        val HELPERS = listOf("WebKitWebProcess", "WebKitNetworkProcess")
    }
}
