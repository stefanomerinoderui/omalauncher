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

    @Test fun anUnknownNameHasNoIcon() {
        assertNull(resolveLinuxIcon(folder.root, "applications-games"))
    }
}
