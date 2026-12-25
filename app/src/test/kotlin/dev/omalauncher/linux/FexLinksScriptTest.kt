package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class FexLinksScriptTest {
    @get:Rule val dir = TemporaryFolder()

    private val local by lazy { File(dir.root, "home/.fex-emu/RootFS/Arch/var/lib/pacman/local").apply { mkdirs() } }
    private val out by lazy { File(dir.root, "x86") }

    private fun pkg(
        name: String,
        vararg files: String,
        dependency: Boolean = false,
        depends: String = "glibc",
    ) = File(local, "$name-1.0-1").apply {
        mkdirs()
        val reason = if (dependency) "%REASON%\n1\n\n" else ""
        File(this, "desc").writeText("%NAME%\n$name\n\n$reason%DEPENDS%\n$depends\n\n")
        File(this, "files").writeText("%FILES%\nusr/\nusr/bin/\n" + files.joinToString("") { "$it\n" } + "\n")
    }

    private fun link() {
        val script = File("src/main/assets/fex/fexlinks.sh")
        val process =
            ProcessBuilder("sh", script.absolutePath)
                .apply {
                    environment()["HOME"] = File(dir.root, "home").path
                    environment()["FEXLINKS_DIR"] = out.path
                }.redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
    }

    private fun runner(program: String) = Files.readSymbolicLink(File(out, "bin/$program").toPath()).toString()

    private fun linked() = File(out, "bin").list().orEmpty().sorted()

    @Test fun linksTheProgramsOfPackagesTheUserInstalled() {
        pkg("xorg-xeyes", "usr/bin/xeyes", "usr/share/doc/xeyes")
        pkg("tauri-app", "usr/bin/tauri-app", depends = "gtk3\nwebkit2gtk-4.1>=2.40")
        pkg("steam", "usr/bin/steam", "usr/bin/steam-runtime")
        pkg("libfoo", "usr/bin/foo-config", dependency = true)
        pkg("gcc", "usr/bin/gcc")

        link()

        assertEquals(listOf("steam", "steam-runtime", "tauri-app", "xeyes"), linked())
        assertEquals("../run", runner("xeyes"))
        assertEquals("../run-webkit", runner("tauri-app"))
        assertEquals("../run-steam", runner("steam"))
        assertEquals("../run-steam", runner("steam-runtime"))
        assertTrue(File(out, "run").canExecute())
    }

    @Test fun aRemovedPackagesProgramsGo() {
        val eyes = pkg("xorg-xeyes", "usr/bin/xeyes")
        link()
        eyes.deleteRecursively()

        link()

        assertFalse(File(out, "bin/xeyes").exists())
        assertTrue(linked().isEmpty())
    }
}
