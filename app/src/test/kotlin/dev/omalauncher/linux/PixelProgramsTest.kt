package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PixelProgramsTest {
    @get:Rule
    val proc = TemporaryFolder()

    private fun process(
        pid: Int,
        library: String,
    ) = File(proc.newFolder(pid.toString()), "maps").writeText(
        "55a000-55b000 r-xp 00000000 00:00 0 /data/arch/usr/bin/program\n7f1000-7f9000 r-xp 00000000 08:01 12 /data/arch/$library\n",
    )

    @Test
    fun wineAndSdlProgramsSizeThemselvesInPixels() {
        process(1, "usr/lib/libgtk-4.so.1")
        process(2, "opt/GE-Proton/files/lib/wine/aarch64-unix/winewayland.so")
        process(3, "usr/lib/libSDL3.so.0")
        process(4, "usr/lib/libSDL2-2.0.so.0")
        assertEquals(listOf(false, true, true, true), (1..4).map { sizesItselfInPixels(it, proc.root) })
    }

    @Test
    fun aProgramThatCantBeReadStaysAsItWas() {
        assertEquals(true, sizesItselfInPixels(9, proc.root))
        assertEquals(false, sizesItselfInPixels(0, proc.root))
    }
}
