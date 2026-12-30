package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LinuxIconTest {
    @get:Rule val folder = TemporaryFolder()

    private fun icon(path: String) =
        File(folder.root, path).apply {
            parentFile?.mkdirs()
            writeText("icon")
        }

    @Test fun findsAUsersIconInAnySize() {
        val installed = icon("root/.local/share/icons/hicolor/128x128/apps/steam_icon_541640.png")

        assertEquals(installed, resolveLinuxIcon(folder.root, "steam_icon_541640"))
    }

    @Test fun aSmallIconIsUsedWhenThereIsNoOther() {
        val small = icon("root/.local/share/icons/hicolor/32x32/apps/steam_icon_548430.png")

        assertEquals(small, resolveLinuxIcon(folder.root, "steam_icon_548430"))
    }

    @Test fun aSharperIconWinsOverASmallOne() {
        icon("usr/share/icons/hicolor/32x32/apps/mpv.png")
        val sharp = icon("root/.local/share/icons/hicolor/scalable/apps/mpv.svg")

        assertEquals(sharp, resolveLinuxIcon(folder.root, "mpv"))
    }

    @Test fun anUnknownNameHasNoIcon() {
        assertNull(resolveLinuxIcon(folder.root, "applications-games"))
    }
}
