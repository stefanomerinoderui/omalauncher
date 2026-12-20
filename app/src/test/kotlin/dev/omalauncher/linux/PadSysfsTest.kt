package dev.omalauncher.linux

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PadSysfsTest {
    private fun sys(): Path = Files.createTempDirectory("sys")

    private fun layout(): Path {
        val root = sys()
        val guest = Files.createDirectories(root.resolve("sys"))
        for ((path, text) in PadSysfs.files()) {
            Files.createDirectories(root.resolve(path).parent)
            Files.writeString(root.resolve(path), text)
        }
        for ((path, target) in PadSysfs.links()) {
            Files.createDirectories(root.resolve(path).parent)
            Files.createSymbolicLink(root.resolve(path), Paths.get(target))
        }
        Files.createDirectories(guest.resolve("devices/virtual"))
        Files.createDirectories(guest.resolve("class"))
        Files.move(root.resolve(PadSysfs.VIRTUAL_INPUT), guest.resolve("devices/virtual/input"))
        Files.move(root.resolve(PadSysfs.CLASS_INPUT), guest.resolve("class/input"))
        return guest
    }

    @Test fun theClassEntryResolvesToTheEventDevice() {
        val sys = layout()
        assertEquals(sys.resolve("devices/virtual/input/input0/event0").toRealPath(), sys.resolve("class/input/event0").toRealPath())
    }

    @Test fun bothSubsystemLinksLeadBackToTheInputClass() {
        val sys = layout()
        val classInput = sys.resolve("class/input").toRealPath()
        assertEquals(classInput, sys.resolve("devices/virtual/input/input0/subsystem").toRealPath())
        assertEquals(classInput, sys.resolve("devices/virtual/input/input0/event0/subsystem").toRealPath())
    }

    @Test fun theEventNodeNamesItsDeviceNumbers() {
        val text = PadSysfs.files().getValue("${PadSysfs.VIRTUAL_INPUT}/input0/event0/uevent")
        assertTrue("MAJOR=13" in text && "MINOR=64" in text && "DEVNAME=input/event0" in text)
    }

    @Test fun theParentIsAnXbox360ControllerOverUsb() {
        val text = PadSysfs.files().getValue("${PadSysfs.VIRTUAL_INPUT}/input0/uevent")
        assertTrue("PRODUCT=3/45e/28e/110" in text)
    }

    @Test fun theUdevDatabaseMarksItAJoystickByDeviceNumberAndName() {
        val data = PadSysfs.files()
        assertTrue("E:ID_INPUT_JOYSTICK=1" in data.getValue("${PadSysfs.UDEV}/data/c13:64"))
        assertTrue("E:ID_INPUT_JOYSTICK=1" in data.getValue("${PadSysfs.UDEV}/data/+input:input0"))
    }
}
