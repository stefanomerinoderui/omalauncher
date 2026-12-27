package dev.omalauncher.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class FexProcessTest {
    @Test
    fun detectsFexByCmdlineOrMappedBinary() {
        val proc = createTempDirectory("proc-fex").toFile()
        try {
            File(proc, "101").apply {
                mkdirs()
                File(this, "cmdline").writeBytes("/usr/bin/krita\u0000".toByteArray())
                File(this, "maps").writeText("55a000-55b000 r-xp 00000000 00:00 0 /data/arch/usr/bin/krita\n")
            }
            File(proc, "202").apply {
                mkdirs()
                File(this, "cmdline").writeBytes("/usr/bin/FEX\u0000/home/user/game.exe\u0000".toByteArray())
                File(this, "maps").writeText("")
            }
            File(proc, "303").apply {
                mkdirs()
                File(this, "cmdline").writeBytes("game.exe\u0000".toByteArray())
                File(this, "maps").writeText("7f1000-7f9000 r-xp 00000000 08:01 12 /data/files/arch/usr/bin/FEX\n")
            }
            assertFalse(isFexProcess(0, proc))
            assertFalse(isFexProcess(999, proc))
            assertFalse(isFexProcess(101, proc))
            assertTrue(isFexProcess(202, proc))
            assertTrue(isFexProcess(303, proc))
        } finally {
            proc.deleteRecursively()
        }
    }
}
