package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotStartupTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun f2fsProbeReturnsFalseOnNormalDirectoryAndCleansUp() {
        assertEquals(false, Proot.probeF2fsBug(dir.root))
        assertTrue(dir.root.list().orEmpty().isEmpty())
    }
}
