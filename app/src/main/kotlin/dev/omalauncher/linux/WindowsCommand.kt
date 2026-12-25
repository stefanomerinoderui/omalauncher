package dev.omalauncher.linux

import androidx.annotation.MainThread
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str

class ProgramWindow(
    val pid: Int,
    val app: String,
    val title: String,
)

class WindowsCommand(
    private val windows: () -> List<ProgramWindow>,
) {
    @MainThread
    internal fun run(): PhoneAnswer = PhoneAnswer.Ok(Lst(windows().map { Obj(mapOf("pid" to Num(it.pid.toDouble()), "app" to Str(it.app), "title" to Str(it.title))) }))
}
