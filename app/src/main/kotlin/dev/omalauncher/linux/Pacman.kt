package dev.omalauncher.linux

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.R
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File

data class Package(
    val name: String,
    val version: String,
    val description: String,
    val repo: String?,
    val installed: Boolean,
    val x86: Boolean = false,
) {
    val key get() = if (x86 && repo != AUR) "x86:$name" else name
}

private const val X86_CLEAN_CACHE = "rm -rf \"${'$'}HOME\"/.fex-emu/pkgcache/*"

internal fun parseSearch(out: String): List<Package> {
    val results = mutableListOf<Package>()
    val lines = out.lines()
    var i = 0
    while (i < lines.size) {
        val header = lines[i]
        // "extra/btop 1.3.2-1 (group) [installed]" followed by an indented description.
        if (header.isEmpty() || header[0].isWhitespace() || '/' !in header.substringBefore(' ')) {
            i++
            continue
        }
        val parts = header.split(' ')
        val description = lines.getOrNull(i + 1)?.takeIf { it.startsWith(" ") }?.trim().orEmpty()
        results +=
            Package(
                name = parts[0].substringAfter('/'),
                version = parts.getOrElse(1) { "" },
                description = description,
                repo = parts[0].substringBefore('/'),
                installed = "[installed" in header,
            )
        i += 2
    }
    return results
}

internal fun mergeSearch(
    query: String,
    native: List<Package>,
    x86: List<Package>,
    aur: List<Package>,
    local: Set<String>,
    x86Local: Set<String>,
): List<Package> {
    val names = native.mapTo(HashSet()) { it.name }
    val fromX86 = x86.filter { it.name !in names && !it.name.startsWith("lib32-") }.map { it.copy(x86 = true) }
    val fromAur =
        aur.filter { it.name !in names }.map {
            val onlyX86 = it.name !in local && it.name in x86Local
            it.copy(installed = it.name in local || onlyX86, x86 = onlyX86)
        }
    val lower = query.lowercase()
    return (native + fromX86 + fromAur).sortedWith(
        compareBy<Package>(
            { it.name != lower },
            { !it.name.startsWith(lower) },
            { lower !in it.name },
            { if (it.repo == AUR) 2 else if (it.x86) 1 else 0 },
            { it.name },
        ),
    )
}

private const val LOCAL_DB = "var/lib/pacman/local"

private const val PREBUILT = "-bin"

internal fun nativeVersions(
    x86: Collection<String>,
    inRepos: Set<String>,
): Map<String, String> = x86.mapNotNull { name -> listOf(name, name.removeSuffix(PREBUILT)).firstOrNull { it in inRepos }?.let { name to it } }.toMap()

@WorkerThread
internal fun hasProgram(
    localDb: File,
    pkg: Package,
): Boolean {
    val files = File(localDb, "${pkg.name}-${pkg.version}/files").takeIf { it.isFile } ?: return false
    return files.useLines { lines -> lines.any { it.startsWith("usr/bin/") && !it.endsWith('/') } }
}

/** The local database names a package's directory `name-pkgver-pkgrel`, where neither version part may contain a dash. */
internal fun packageName(dir: String) = dir.substringBeforeLast('-').substringBeforeLast('-')

class Pacman(
    private val context: Context,
    private val proot: Proot,
) {
    val lock = Mutex()

    val states = mutableStateMapOf<String, JobState>()

    val revision = mutableIntStateOf(0)

    private val localDb = File(proot.rootfs, LOCAL_DB)

    suspend fun search(query: String): List<Package> =
        coroutineScope {
            val q = query.trim()
            val aur = async { Aur.search(q) }
            val x86Root = x86Root()
            val x86 = async { if (x86Root == null) emptyList() else searchRepos("fexpacman", q) }
            val native = searchRepos("pacman", q)
            val x86Local = x86Names(x86Root)
            mergeSearch(q, native, x86.await(), aur.await(), localNames(), x86Local).take(MAX_RESULTS)
        }

    private suspend fun searchRepos(
        command: String,
        q: String,
    ): List<Package> = if (q.isEmpty()) emptyList() else parseSearch(output("$command -Ss -- ${shellQuote(q)}"))

    private suspend fun localNames(): Set<String> =
        withContext(Dispatchers.IO) { localNamesNow() }

    @WorkerThread
    private fun localNamesNow(): Set<String> = namesIn(localDb)

    private fun namesIn(db: File): Set<String> = db.list().orEmpty().mapTo(HashSet(), ::packageName)

    fun isCore(pkg: Package) = if (pkg.x86) pkg.name in x86BasePackages(proot.rootfs) else pkg.name in CorePackages.PROTECTED

    suspend fun withoutRemoved(packages: List<String>): List<String> = localNames().let { local -> packages.filter { it !in CorePackages.OPTIONAL || it in local } }

    suspend fun installed(): List<Package> = withContext(Dispatchers.IO) { (installedIn(localDb) + x86Installed()).sortedBy { it.name } }

    @WorkerThread
    private fun x86Installed(): List<Package> {
        val root = x86Rootfs(proot.rootfs) ?: return emptyList()
        val base = x86BasePackages(proot.rootfs)
        return installedIn(File(root, LOCAL_DB)).filter { it.name !in base }.map { it.copy(x86 = true) }
    }

    @WorkerThread
    fun addedByUser(): List<String> = installedIn(localDb).map { it.name } - CorePackages.PROTECTED

    @WorkerThread
    fun notInstalled(names: Collection<String>): List<String> {
        val local = localNamesNow()
        return names.distinct().filter { it !in local }
    }

    suspend fun inRepos(names: Collection<String>): Set<String>? = inRepos("pacman", names)

    private suspend fun inRepos(
        command: String,
        names: Collection<String>,
    ): Set<String>? {
        if (names.isEmpty()) return emptySet()
        val patterns = names.joinToString(" ") { "-e ${shellQuote(it)}" }
        val lines = output("all=\$($command -Slq) && [ -n \"\$all\" ] && echo $LISTED && printf '%s\\n' \"\$all\" | grep -Fx $patterns || true").lines().map { it.trim() }
        return if (LISTED in lines) lines.toSet() - LISTED else null
    }

    suspend fun installAll(
        names: List<String>,
        publish: (JobState) -> Unit,
    ) = run(names.joinToString(" "), R.string.linux_job_installing, pacmanInstall(names), publish)

    suspend fun nativeVersions(installed: List<Package>): Map<String, String> {
        val db = File(x86Root() ?: return emptyMap(), LOCAL_DB)
        val programs = withContext(Dispatchers.IO) { installed.filter { it.x86 && hasProgram(db, it) }.map { it.name } }
        return nativeVersions(programs, inRepos(programs.flatMap { listOf(it, it.removeSuffix(PREBUILT)) }.distinct()).orEmpty())
    }

    suspend fun switchToNative(
        pkg: Package,
        native: String,
    ) = run(pkg.key, R.string.linux_job_installing, "${pacmanInstall(listOf(native))} && ${removal(pkg.name, x86 = true)}")

    suspend fun installFromAur(name: String) = run(name, R.string.linux_job_building, "/usr/local/lib/aur/install.sh ${shellQuote(name)}")

    suspend fun install(pkg: Package) =
        when {
            pkg.repo == AUR && isX86OnlyAur(pkg.name) -> run(pkg.key, R.string.linux_job_installing, "fexyay -S ${shellQuote(pkg.name)}")
            pkg.repo == AUR -> installFromAur(pkg.name)
            pkg.x86 -> run(pkg.key, R.string.linux_job_installing, "fexpacman -Syu --noconfirm --needed ${shellQuote(pkg.name)} && $X86_CLEAN_CACHE")
            else -> run(pkg.key, R.string.linux_job_installing, pacmanInstall(listOf(pkg.name)))
        }

    val sources: PackageSources =
        object : PackageSources {
            override suspend fun runsX86() = x86Root() != null

            override suspend fun nativeInstalled() = localNames()

            override suspend fun native(name: String) = inRepos(listOf(name))?.contains(name)

            override suspend fun aurSrcinfo(name: String) = Aur.srcinfo(name)

            override suspend fun x86Installed() = x86Names(x86Root())

            override suspend fun x86(name: String) = inRepos("fexpacman", listOf(name))?.contains(name)

            override suspend fun failureOfInstalling(pkg: Package): List<String>? {
                if (install(pkg)) return null
                return (states[pkg.key] as? JobState.Failed)?.log.orEmpty()
            }
        }

    private suspend fun x86Root(): File? = withContext(Dispatchers.IO) { x86Rootfs(proot.rootfs) }

    private suspend fun x86Names(root: File?): Set<String> =
        withContext(Dispatchers.IO) { root?.let { namesIn(File(it, LOCAL_DB)) }.orEmpty() }

    private suspend fun isX86OnlyAur(name: String): Boolean {
        if (!name.endsWith(PREBUILT) || x86Root() == null) return false
        return Aur.srcinfo(name)?.let(::onlyForX86) == true
    }

    fun managed(): List<Managed> {
        val dir = File(proot.rootfs, "usr/local/lib/aur")
        return listOf(
            "install.sh" to File(dir, "install.sh"),
            "fakeroot" to File(dir, "bin/fakeroot"),
            "yay" to File(proot.rootfs, "usr/local/bin/yay"),
        ).map { (asset, target) ->
            Managed.asset(context, "aur/$asset", target, Policy.Owned, executable = true)
        }
    }

    suspend fun remove(pkg: Package) = remove(pkg.name, pkg.x86, pkg.key)

    suspend fun remove(
        name: String,
        x86: Boolean = false,
        key: String = if (x86) "x86:$name" else name,
    ) = run(key, R.string.linux_job_removing, removal(name, x86))

    private fun removal(
        name: String,
        x86: Boolean,
    ) = "${if (x86) "fexpacman" else "pacman"} -Rns --noconfirm ${shellQuote(name)}"

    private val shell = GuestShell(proot)

    private suspend fun output(script: String): String =
        runCatching { shell.run(script, timeoutSeconds = 30).out }.getOrElse {
            Log.w(TAG, "pacman query failed", it)
            ""
        }

    private suspend fun run(
        name: String,
        @StringRes action: Int,
        script: String,
        publish: (JobState) -> Unit = { if (it == JobState.Idle) states.remove(name) else states[name] = it },
    ): Boolean {
        val (ok, _) = proot.trackedJob(action, script, lock, publish)
        Log.i(TAG, "${context.getString(action)} $name: ${if (ok) "ok" else "failed"}")
        revision.intValue++
        return ok
    }

    companion object {
        private const val TAG = "pacman"
        private const val LISTED = "=listed="

        private const val MAX_RESULTS = 100

        internal fun installedIn(localDb: File): List<Package> =
            localDb
                .listFiles()
                .orEmpty()
                .mapNotNull { dir -> runCatching { parseDesc(File(dir, "desc").readLines()) }.getOrNull() }
                .sortedByDescending { it["INSTALLDATE"]?.toLongOrNull() ?: 0 }
                .distinctBy { it["NAME"] }
                .mapNotNull { fields ->
                    // %REASON% 1 = installed as a dependency; explicit packages have no entry.
                    if (fields["REASON"] == "1") return@mapNotNull null
                    val name = fields["NAME"] ?: return@mapNotNull null
                    Package(name, fields["VERSION"].orEmpty(), fields["DESC"].orEmpty(), null, installed = true)
                }.sortedBy { it.name }

        /** A local db `desc` file: `%KEY%` lines, each followed by its value (first line kept). */
        private fun parseDesc(lines: List<String>): Map<String, String> {
            val fields = HashMap<String, String>()
            for (i in lines.indices) {
                val key = lines[i]
                if (key.length > 2 && key.startsWith('%') && key.endsWith('%')) fields[key.trim('%')] = lines.getOrNull(i + 1).orEmpty()
            }
            return fields
        }

        /**
         * Deletes the local database entries a killed pacman left without a `desc` (#273), and returns their names.
         * pacman writes `desc` only after unpacking a package (an upgrade drops the old version's entry before), so
         * an app killed meanwhile (an update, Android, a force stop) left the folder with just `mtree`, and every later
         * transaction failed with "invalid or corrupted package". The package then counts as not installed; installing
         * it again needs `--overwrite '*'` for the files already there. Only while no pacman runs.
         */
        fun dropUnfinished(localDb: File): List<String> =
            localDb
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory && !File(it, "desc").exists() && runCatching { LauncherData.deleteTree(it) }.isSuccess }
                .map { it.name }
                .sorted()
    }
}
