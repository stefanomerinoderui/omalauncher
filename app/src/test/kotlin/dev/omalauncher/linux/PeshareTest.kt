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

    private val relocatingLoaderSource =
        """
        #define _GNU_SOURCE
        #include <errno.h>
        #include <fcntl.h>
        #include <stdarg.h>
        #include <stdint.h>
        #include <stdio.h>
        #include <stdlib.h>
        #include <string.h>
        #include <sys/mman.h>
        #include <sys/syscall.h>
        #include <unistd.h>

        static char *section;

        long syscall(long number, ...) {
            va_list list;
            va_start(list, number);
            long a[6];
            for (int i = 0; i < 6; i++) a[i] = va_arg(list, long);
            va_end(list);
            if (number == SYS_mprotect && (char *)a[0] == section && (a[2] & PROT_EXEC)) {
                errno = EACCES;
                return -1;
            }
            register long r10 __asm__("r10") = a[3];
            register long r8 __asm__("r8") = a[4];
            register long r9 __asm__("r9") = a[5];
            long result;
            __asm__ volatile("syscall" : "=a"(result) : "a"(number), "D"(a[0]), "S"(a[1]), "d"(a[2]), "r"(r10), "r"(r8), "r"(r9)
                             : "rcx", "r11", "memory");
            if (result < 0 && result > -4096) {
                errno = (int)-result;
                return -1;
            }
            return result;
        }

        static int runs_from_the_copy(char *page) {
            FILE *maps = fopen("/proc/self/maps", "r");
            char line[512], protection[8];
            unsigned long start, end;
            int found = -1;
            while (maps && found < 0 && fgets(line, sizeof line, maps)) {
                if (sscanf(line, "%lx-%lx %7s", &start, &end, protection) != 3) continue;
                if ((uintptr_t)page < start || (uintptr_t)page >= end) continue;
                found = strcmp(protection, "r-xp") ? -2 : strstr(line, "/copies/") != NULL;
            }
            if (maps) fclose(maps);
            return found;
        }

        int main(int argc, char **argv) {
            if (argc < 3) return 2;
            int fd = open(argv[1], O_RDONLY);
            size_t size = (size_t)strtoull(argv[2], NULL, 10);
            size_t aligned = (size + 4095) & ~4095ul;
            section = mmap(NULL, aligned, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (fd < 0 || section == MAP_FAILED) return 3;
            if (mprotect(section, aligned, PROT_READ | PROT_WRITE) || pread64(fd, section, size, 0x200) != (ssize_t)size) return 4;
            section[600 * 4096] = 'r';
            section[601 * 4096] = 's';
            if (mprotect(section, aligned, PROT_READ | PROT_EXEC)) return 5;
            printf("start=%02x end=%02x written=%c%c\n", section[0], section[size - 1], section[600 * 4096], section[601 * 4096]);
            printf("copy=%d,%d,%d,%d,%d\n", runs_from_the_copy(section), runs_from_the_copy(section + 599 * 4096),
                   runs_from_the_copy(section + 600 * 4096), runs_from_the_copy(section + 601 * 4096),
                   runs_from_the_copy(section + 602 * 4096));
            return 0;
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

    @Test fun onlyWrittenPagesLeaveTheCopyWhenAndroidRefusesToRunAWrittenMapping() {
        assumeTrue("the loader's system calls are x86-64", System.getProperty("os.arch") == "amd64")
        val copies = File(dir.root, "copies").apply { mkdirs() }
        val loaderC = File(dir.root, "relocating.c").apply { writeText(relocatingLoaderSource) }
        val lib = File(dir.root, "libpeshare.so")
        val loader = File(dir.root, "relocating")
        val (c1, o1) = run(listOf("cc", "-shared", "-fPIC", "-O2", source.absolutePath, "-o", lib.absolutePath))
        assertEquals(o1, 0, c1)
        val (c2, o2) = run(listOf("cc", "-O2", "-rdynamic", loaderC.absolutePath, "-o", loader.absolutePath))
        assertEquals(o2, 0, c2)
        val size = 4 * 1024 * 1024 + 512
        val dll = File(dir.root, "libcef.dll")
        writePe(dll, size, 0x11)

        val env = mapOf("PESHARE_DIR" to copies.absolutePath, "LD_PRELOAD" to lib.absolutePath)
        val (code, out) = run(listOf(loader.absolutePath, dll.absolutePath, size.toString()), env)
        assertEquals(out, 0, code)
        assertTrue(out, "start=11 end=14 written=rs" in out)
        assertTrue(out, "copy=1,1,0,0,1" in out)
    }
}
