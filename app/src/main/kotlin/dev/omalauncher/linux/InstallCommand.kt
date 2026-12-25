package dev.omalauncher.linux

import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.bool

interface PackageSources {
    suspend fun nativeInstalled(): Set<String>

    suspend fun native(name: String): Boolean?

    suspend fun aurSrcinfo(name: String): String?

    suspend fun x86Installed(): Set<String>

    suspend fun x86(name: String): Boolean?

    suspend fun runsX86(): Boolean

    suspend fun failureOfInstalling(pkg: Package): List<String>?
}

class InstallCommand(
    private val sources: PackageSources,
) {
    private sealed interface Choice {
        class Found(
            val pkg: Package,
            val from: String,
        ) : Choice

        class None(
            val why: String,
        ) : Choice
    }

    internal suspend fun run(args: List<String>): PhoneAnswer {
        val name = args.singleOrNull()?.takeIf(NAME::matches) ?: return PhoneAnswer.Usage("install: a package's name")
        return when (val choice = choose(name)) {
            is Choice.None -> PhoneAnswer.Error(choice.why)
            is Choice.Found -> install(choice)
        }
    }

    private suspend fun install(choice: Choice.Found): PhoneAnswer {
        val pkg = choice.pkg
        val failure = if (pkg.installed) null else sources.failureOfInstalling(pkg)
        if (failure != null) return PhoneAnswer.Error("${pkg.name} (${choice.from}) didn't install: ${failure.takeLast(FAILURE_LINES).joinToString("\n")}")
        return PhoneAnswer.Ok(Obj(mapOf("package" to Str(pkg.name), "from" to Str(choice.from), "wasInstalled" to bool(pkg.installed))))
    }

    private suspend fun choose(name: String): Choice {
        val here = sources.nativeInstalled()
        val native = sources.native(name) ?: return Choice.None("the package lists can't be read; try pacman -Sy")
        if (native) return Choice.Found(found(name, name in here), NATIVE)
        val inAur = listOf(name, "$name-bin").mapNotNull { n -> sources.aurSrcinfo(n)?.takeIf { PACKAGE_LINE in it }?.let { n to onlyForX86(it) } }
        inAur.firstOrNull { (_, onlyX86) -> !onlyX86 }?.let { (n, _) -> return Choice.Found(found(n, n in here, repo = AUR), AUR) }
        val prebuiltX86 = inAur.firstOrNull { (n, _) -> n.endsWith("-bin") }?.first
        if (!sources.runsX86()) {
            return Choice.None(if (inAur.isEmpty()) "no package called $name" else "$name is for x86 only, which needs FEX (settings › linux)")
        }
        val there = sources.x86Installed()
        if (sources.x86(name) == true) return Choice.Found(found(name, name in there, x86 = true), X86)
        if (prebuiltX86 != null) return Choice.Found(found(prebuiltX86, prebuiltX86 in there, repo = AUR, x86 = true), X86_AUR)
        return Choice.None(if (inAur.isEmpty()) "no package called $name" else "$name in the AUR is for x86 only and not prebuilt")
    }

    private fun found(
        name: String,
        installed: Boolean,
        repo: String? = null,
        x86: Boolean = false,
    ) = Package(name, version = "", description = "", repo = repo, installed = installed, x86 = x86)

    private companion object {
        val NAME = Regex("[A-Za-z0-9@_+][A-Za-z0-9@._+-]*")
        const val PACKAGE_LINE = "pkgname = "
        const val NATIVE = "native"
        const val X86 = "x86"
        const val X86_AUR = "x86 aur"
        const val FAILURE_LINES = 5
    }
}
