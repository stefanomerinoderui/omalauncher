package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class X86SearchTest {
    @get:Rule val db = TemporaryFolder()

    private fun pkg(
        name: String,
        repo: String = "extra",
    ) = Package(name, "1", "", repo, installed = false)

    @Test fun readsPacmansSearchOutput() {
        val found = parseSearch("extra/xorg-xeyes 1.3.0-1 [installed]\n    Eyes\nnoise\n")
        assertEquals(listOf(Package("xorg-xeyes", "1.3.0-1", "Eyes", "extra", installed = true)), found)
    }

    @Test fun addsX86PackagesTheNativeReposLack() {
        val merged =
            mergeSearch(
                "foo",
                native = listOf(pkg("foo-docs")),
                x86 = listOf(pkg("foo"), pkg("foo-docs"), pkg("lib32-foo", "multilib")),
                aur = listOf(pkg("foo-bin", AUR), pkg("foo-docs", AUR)),
                local = emptySet(),
                x86Local = setOf("foo-bin"),
            )

        assertEquals(listOf("x86:foo", "foo-docs", "foo-bin"), merged.map { it.key })
        assertTrue(merged.last().installed && merged.last().x86)
        assertFalse(merged[1].x86)
    }

    @Test fun onlyAPackageBuiltForX86AloneGoesToFex() {
        assertTrue(onlyForX86("pkgbase = a\n\tarch = x86_64\n\tdepends = b\n"))
        assertFalse(onlyForX86("\tarch = x86_64\n\tarch = aarch64\n"))
        assertFalse(onlyForX86("\tarch = any\n"))
        assertFalse(onlyForX86(""))
    }

    @Test fun aNativeVersionHasTheSameNameOrTheOneWithoutBin() {
        val native = nativeVersions(listOf("btop", "zed-bin", "steam", "yq-bin"), setOf("btop", "zed", "yq-bin", "yq"))
        assertEquals(mapOf("btop" to "btop", "zed-bin" to "zed", "yq-bin" to "yq-bin"), native)
    }

    @Test fun onlyPackagesWithAProgramAreOfferedNatively() {
        fun entry(
            name: String,
            files: String,
        ) = Package(name, "1:2-1", "", null, installed = true, x86 = true).also {
            File(db.root, "$name-1:2-1").apply { mkdirs() }.resolve("files").writeText("%FILES%\n$files\n")
        }
        assertTrue(hasProgram(db.root, entry("btop", "usr/\nusr/bin/\nusr/bin/btop")))
        assertFalse(hasProgram(db.root, entry("zlib", "usr/\nusr/bin/\nusr/lib/libz.so")))
        assertFalse(hasProgram(db.root, Package("gone", "1", "", null, installed = true, x86 = true)))
    }

    @Test fun x86UpdatesAreMarkedAndAFailedX86CheckKeepsTheNativeOnes() {
        val both = "#pacman\nbash 1 -> 2\n#x86\nmesa 3 -> 4\n#mise\n{}"
        assertEquals(listOf("bash 1 → 2", "mesa 3 → 4 (x86)"), SystemUpdates.parsePackages(both))
        assertEquals(listOf("bash 1 → 2"), SystemUpdates.parsePackages("#pacman\nbash 1 -> 2\n#mise\n"))
    }
}
