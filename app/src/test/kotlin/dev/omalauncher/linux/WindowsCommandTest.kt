package dev.omalauncher.linux

import dev.omalauncher.widgets.lang.Json
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowsCommandTest {
    @Test fun listsEachWindowWithItsProcess() {
        val answer = WindowsCommand { listOf(ProgramWindow(42, "gta5.exe", "Grand Theft Auto V")) }.run()
        val expected = Obj(mapOf("pid" to Num(42.0), "app" to Str("gta5.exe"), "title" to Str("Grand Theft Auto V")))
        assertEquals("ok\n" + Json.write(Lst(listOf(expected))), answer.text)
    }
}
