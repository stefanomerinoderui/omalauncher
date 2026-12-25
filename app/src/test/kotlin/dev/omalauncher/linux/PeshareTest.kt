package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

class PeshareTest {
    @get:Rule val dir = TemporaryFolder()

    private val source = File("src/main/assets/fex/peshare.c")

    private val loaderSource =
        """
        #define _GNU_SOURCE
        #define _LARGEFILE64_SOURCE
        #include <fcntl.h>
        #include <stdint.h>
        #include <stdio.h>
        #include <stdlib.h>
        #include <string.h>
        #include <sys/mman.h>
        #include <unistd.h>

        int main(int argc, char **argv) {
            if (argc < 3) return 2;
            int fd = open(argv[1], O_RDONLY);
            if (fd < 0) return 3;
            size_t size = (size_t)strtoull(argv[2], NULL, 10);
            size_t aligned = (size + 4095) & ~4095ul;
            void *buf = mmap(NULL, aligned, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (buf == MAP_FAILED) return 4;
            if (mprotect(buf, aligned, PROT_READ | PROT_WRITE) != 0) return 5;
            ssize_t got = pread64(fd, buf, size, 0x200);
            if (got != (ssize_t)size) return 6;
            unsigned char *p = buf;
            printf("bytes=%02x%02x%02x%02x\n", p[0], p[1], p[size - 2], p[size - 1]);
            FILE *maps = fopen("/proc/self/maps", "r");
            int mapped_from_cache = 0;
            char line[512];
            while (maps && fgets(line, sizeof line, maps)) {
                if (strstr(line, "/copies/")) mapped_from_cache = 1;
            }
            if (maps) fclose(maps);
            printf("shared=%d\n", mapped_from_cache);
            close(fd);
            return mapped_from_cache ? 0 : 7;
        }
        """.trimIndent() + "\n"

    private fun run(
        cmd: List<String>,
        env: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val process =
            ProcessBuilder(cmd)
                .apply { environment().putAll(env) }
                .redirectErrorStream(true)
                .start()
        val out = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return process.exitValue() to out
    }

    private fun writePe(
        file: File,
        sectionSize: Int,
        marker: Byte,
    ) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0x200L + sectionSize)
            raf.seek(0)
            raf.write(byteArrayOf('M'.code.toByte(), 'Z'.code.toByte()))
            raf.seek(0x200)
            raf.write(byteArrayOf(marker, (marker + 1).toByte()))
            raf.seek(0x200L + sectionSize - 2)
            raf.write(byteArrayOf((marker + 2).toByte(), (marker + 3).toByte()))
        }
    }

    @Test fun sharesUnalignedSectionAndPrunesOldVersionCopiesOn64And32Bit() {
        val libDir = File(dir.root, "peshare/lib").apply { mkdirs() }
        val lib32Dir = File(dir.root, "peshare/lib32").apply { mkdirs() }
        val copies = File(dir.root, "peshare/copies").apply { mkdirs() }
        val loaderC = File(dir.root, "loader.c").apply { writeText(loaderSource) }

        val lib64 = File(libDir, "libpeshare.so")
        val loader64 = File(dir.root, "loader64")
        val (c1, o1) = run(listOf("cc", "-shared", "-fPIC", "-O2", "-Wall", "-Wextra", source.absolutePath, "-o", lib64.absolutePath))
        assertEquals(o1, 0, c1)
        val (c2, o2) = run(listOf("cc", "-O2", loaderC.absolutePath, "-o", loader64.absolutePath))
        assertEquals(o2, 0, c2)

        val size = 4 * 1024 * 1024 + 512
        val dll = File(dir.root, "libcef.dll")
        writePe(dll, size, 0x11)

        val env = mapOf("PESHARE_DIR" to copies.absolutePath, "LD_PRELOAD" to "${File(dir.root, "peshare").absolutePath}/\$LIB/libpeshare.so")
        val (r1, out1) = run(listOf(loader64.absolutePath, dll.absolutePath, size.toString()), env)
        assertEquals(out1, 0, r1)
        assertTrue(out1, "bytes=11121314" in out1)
        assertTrue(out1, "shared=1" in out1)
        val firstCopies = copies.list().orEmpty().toList()
        assertEquals(1, firstCopies.size)

        dll.setLastModified(dll.lastModified() + 5_000)
        writePe(dll, size, 0x21)
        val (r2, out2) = run(listOf(loader64.absolutePath, dll.absolutePath, size.toString()), env)
        assertEquals(out2, 0, r2)
        assertTrue(out2, "bytes=21222324" in out2)
        val secondCopies = copies.list().orEmpty().toList()
        assertEquals(1, secondCopies.size)
        assertTrue(secondCopies.single() != firstCopies.single())

        val lib32 = File(lib32Dir, "libpeshare.so")
        val loader32 = File(dir.root, "loader32")
        val (c3, _) = run(listOf("cc", "-m32", "-shared", "-fPIC", "-O2", "-Wall", "-Wextra", source.absolutePath, "-o", lib32.absolutePath))
        val (c4, _) = run(listOf("cc", "-m32", "-O2", loaderC.absolutePath, "-o", loader32.absolutePath))
        assumeTrue("host lacks 32-bit multilib C toolchain", c3 == 0 && c4 == 0)

        val (r3, out3) = run(listOf(loader32.absolutePath, dll.absolutePath, size.toString()), env)
        assertEquals(out3, 0, r3)
        assertTrue(out3, "bytes=21222324" in out3)
        assertTrue(out3, "shared=1" in out3)
        assertTrue(out3, "ERROR: ld.so" !in out3)
    }
}
