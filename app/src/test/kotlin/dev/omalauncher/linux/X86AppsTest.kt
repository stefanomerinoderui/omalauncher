package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class X86AppsTest {
    @get:Rule val dir = TemporaryFolder()

    private val rootfs by lazy { dir.newFolder("rootfs") }
    private val applications by lazy { dir.newFolder("applications") }
    private val x86 by lazy { File(rootfs, "root/.fex-emu/RootFS/Arch") }

    private fun write(
        root: File,
        path: String,
        text: String = "",
    ) = File(root, path).apply {
        parentFile!!.mkdirs()
        writeText(text)
    }

    private fun entry(
        root: File,
        id: String,
        name: String = id,
        exec: String = id,
        extra: String = "",
    ) = write(root, "usr/share/applications/$id.desktop", "[Desktop Entry]\nType=Application\nName=$name\nExec=$exec\n$extra")

    private fun installFex() {
        write(rootfs, "usr/bin/FEX")
        x86.mkdirs()
    }

    private fun apps() = loadLinuxApps(rootfs, applications, x86Rootfs(rootfs))

    @Test fun findsTheX86SystemOnlyWithFexInstalled() {
        x86.mkdirs()
        assertNull(x86Rootfs(rootfs))
        write(rootfs, "usr/bin/FEX")
        assertEquals(x86, x86Rootfs(rootfs))
        write(rootfs, "root/.fex-emu/Config.json", """{"Config": {"RootFS": "Other"}}""")
        assertNull(x86Rootfs(rootfs))
    }

    @Test fun x86AppsAreListedUnlessANativeOrHiddenEntryTakesTheirPlace() {
        installFex()
        entry(x86, "game", exec = "/opt/game/run %U")
        entry(x86, "shared")
        entry(rootfs, "shared", exec = "native-shared")
        entry(x86, "hidden")
        write(applications, "hidden.desktop", "[Desktop Entry]\nType=Application\nName=h\nExec=h\nNoDisplay=true\n")
        entry(x86, "other-id", name = "Same")
        entry(rootfs, "native-id", name = "Same")

        val listed = apps().associateBy { it.id }

        assertEquals(setOf("game", "shared", "native-id"), listed.keys)
        assertEquals("FEX /usr/bin/env /opt/game/run", listed.getValue("game").exec)
        assertEquals(true, listed.getValue("game").x86)
        assertEquals("native-shared", listed.getValue("shared").exec)
    }

    @Test fun aWebKitProgramStartsThroughFexwebkit() {
        installFex()
        entry(x86, "web", exec = "env FOO=1 /usr/bin/web-app")
        val link = File(rootfs, "usr/local/share/omalauncher/x86/bin/web-app")
        link.parentFile!!.mkdirs()
        Files.createSymbolicLink(link.toPath(), File("../run-webkit").toPath())

        assertEquals("fexwebkit env env FOO=1 /usr/bin/web-app", apps().single().exec)
    }

    @Test fun steamStartsThroughFexsteam() {
        installFex()
        entry(x86, "steam", exec = "/usr/bin/steam-runtime %U")
        val link = File(rootfs, "usr/local/share/omalauncher/x86/bin/steam-runtime")
        link.parentFile!!.mkdirs()
        Files.createSymbolicLink(link.toPath(), File("../run-steam").toPath())

        assertEquals("fexsteam", apps().single().exec)
    }

    @Test fun anX86PackageCanBeUninstalledButNotTheSystemsOwn() {
        installFex()
        write(rootfs, "usr/local/share/omalauncher/fex/rootfs-packages", "mesa\n")
        entry(x86, "eyes")
        entry(x86, "mesa-demo")
        write(x86, "var/lib/pacman/local/xorg-xeyes-1.0-1/files", "%FILES%\nusr/share/applications/eyes.desktop\n")
        write(x86, "var/lib/pacman/local/mesa-1.0-1/files", "%FILES%\nusr/share/applications/mesa-demo.desktop\n")

        assertEquals(mapOf("eyes" to AppRemoval.Package("xorg-xeyes", x86 = true)), AppRemovals(rootfs, applications).of(apps()))
    }
}
