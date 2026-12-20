package dev.omalauncher.linux

import android.system.Os
import dev.omalauncher.storage.LauncherData
import java.io.File

class PadSysfs(
    private val root: File,
) {
    val classInput = File(root, CLASS_INPUT)
    val virtualInput = File(root, VIRTUAL_INPUT)
    val udev = File(root, UDEV)

    fun prepare() {
        listOf(classInput, virtualInput, udev).forEach(LauncherData::deleteTree)
        for ((path, text) in files()) File(root, path).apply { parentFile?.mkdirs() }.writeText(text)
        for ((path, target) in links()) {
            val link = File(root, path).apply { parentFile?.mkdirs() }
            Os.symlink(target, link.path)
        }
    }

    companion object {
        const val CLASS_INPUT = "class-input"
        const val VIRTUAL_INPUT = "virtual-input"
        const val UDEV = "udev"
        const val NAME = "Xbox 360 Controller"

        private const val INPUT_UEVENT = "PRODUCT=3/45e/28e/110\nNAME=\"$NAME\"\nPHYS=\"omalauncher/input0\"\nUNIQ=\"\"\nPROP=0\nEV=20000b\n"
        private const val EVENT_UEVENT = "MAJOR=13\nMINOR=64\nDEVNAME=input/event0\n"
        private const val UDEV_DB = "I:1\nE:ID_INPUT=1\nE:ID_INPUT_JOYSTICK=1\nG:seat\n"

        fun files() =
            mapOf(
                "$VIRTUAL_INPUT/input0/uevent" to INPUT_UEVENT,
                "$VIRTUAL_INPUT/input0/name" to "$NAME\n",
                "$VIRTUAL_INPUT/input0/event0/uevent" to EVENT_UEVENT,
                "$VIRTUAL_INPUT/input0/event0/dev" to "13:64\n",
                "$UDEV/data/c13:64" to UDEV_DB,
                "$UDEV/data/+input:input0" to UDEV_DB,
            )

        fun links() =
            mapOf(
                "$CLASS_INPUT/event0" to "../../devices/virtual/input/input0/event0",
                "$VIRTUAL_INPUT/input0/subsystem" to "../../../../class/input",
                "$VIRTUAL_INPUT/input0/event0/subsystem" to "../../../../../class/input",
            )
    }
}
