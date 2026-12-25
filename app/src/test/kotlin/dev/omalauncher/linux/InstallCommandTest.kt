package dev.omalauncher.linux

import dev.omalauncher.linux.PhoneBridge.Answer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallCommandTest {
    private class Sources(
        val repos: Set<String>? = emptySet(),
        val aur: Map<String, String> = emptyMap(),
        val x86Repos: Set<String> = emptySet(),
        val installed: Set<String> = emptySet(),
        val hasFex: Boolean = true,
        val failure: List<String>? = null,
    ) : PackageSources {
        val done = ArrayList<Package>()

        override suspend fun runsX86() = hasFex

        override suspend fun nativeInstalled() = installed

        override suspend fun native(name: String) = repos?.contains(name)

        override suspend fun aurSrcinfo(name: String) = aur[name]?.let { arch -> "pkgbase = $name\n\tarch = $arch\n\npkgname = $name\n" }

        override suspend fun x86Installed() = emptySet<String>()

        override suspend fun x86(name: String) = name in x86Repos

        override suspend fun failureOfInstalling(pkg: Package) = failure.also { done += pkg }
    }

    private fun Sources.run(vararg args: String) = runBlocking { InstallCommand(this@run).run(args.toList()) }

    private fun Answer.field(name: String): String = JSONObject(text.removePrefix("ok\n")).getString(name)

    private fun assertComesFrom(
        from: String,
        name: String,
        sources: Sources,
    ) {
        val answer = sources.run("tool")
        assertEquals(from, answer.field("from"))
        assertEquals(name, answer.field("package"))
        assertEquals(listOf(name), sources.done.map { it.name })
    }

    @Test
    fun nativeThenAurThenX86ThenX86Aur() {
        val x86Bin = "tool-bin" to "x86_64"
        assertComesFrom("native", "tool", Sources(repos = setOf("tool"), aur = mapOf("tool" to "any"), x86Repos = setOf("tool")))
        assertComesFrom("aur", "tool", Sources(aur = mapOf("tool" to "aarch64", x86Bin), x86Repos = setOf("tool")))
        assertComesFrom("aur", "tool-bin", Sources(aur = mapOf("tool" to "x86_64", "tool-bin" to "aarch64"), x86Repos = setOf("tool")))
        assertComesFrom("x86", "tool", Sources(aur = mapOf(x86Bin), x86Repos = setOf("tool")))
        assertComesFrom("x86 aur", "tool-bin", Sources(aur = mapOf(x86Bin)))
    }

    @Test
    fun anInstalledPackageStaysAsItIs() {
        val sources = Sources(repos = setOf("tool"), installed = setOf("tool"))
        assertEquals("native", sources.run("tool").field("from"))
        assertTrue(sources.done.isEmpty())
    }

    @Test
    fun whatCannotBeInstalledSaysWhy() {
        fun why(sources: Sources) = sources.run("tool").text.removePrefix("error: ")
        assertTrue("FEX" in why(Sources(aur = mapOf("tool" to "x86_64"), hasFex = false)))
        assertTrue("prebuilt" in why(Sources(aur = mapOf("tool" to "x86_64"))))
        assertEquals("no package called tool", why(Sources()))
        assertTrue("pacman -Sy" in why(Sources(repos = null)))
        assertTrue("no space left" in why(Sources(repos = setOf("tool"), failure = listOf("no space left"))))
    }

    @Test
    fun onlyAPackageNameIsTaken() {
        assertTrue(Sources().run() is Answer.Usage)
        assertTrue(Sources().run("-Rns") is Answer.Usage)
        assertTrue(Sources().run("a b") is Answer.Usage)
    }
}
