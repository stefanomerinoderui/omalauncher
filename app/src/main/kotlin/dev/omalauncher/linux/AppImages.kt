package dev.omalauncher.linux

import androidx.annotation.WorkerThread
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AppImage(
    val x86: Boolean,
)

private const val HEADER_SIZE = 20
private const val ELF = "\u007fELF"
private const val TYPE_2 = "AI\u0002"
private const val TYPE_AT = 8
private const val MACHINE_AT = 18
private const val EM_386 = 3
private const val EM_X86_64 = 62
private const val PE_OFFSET_AT = 0x3C
private const val PE_HEADER_SIZE = 24
private const val PE_CHARACTERISTICS_AT = 22
private const val IMAGE_FILE_DLL = 0x2000
private const val MAX_PE_OFFSET = 65536

@WorkerThread
internal fun isWindowsExe(file: File): Boolean =
    runCatching {
        if (!file.isFile || file.length() < PE_OFFSET_AT + 4) return false
        RandomAccessFile(file, "r").use { raf ->
            val dos = ByteArray(PE_OFFSET_AT + 4)
            raf.readFully(dos)
            if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return false
            val offset = leInt(dos, PE_OFFSET_AT)
            if (offset < 64 || offset > MAX_PE_OFFSET || offset.toLong() + PE_HEADER_SIZE > raf.length()) return false
            raf.seek(offset.toLong())
            val pe = ByteArray(PE_HEADER_SIZE)
            raf.readFully(pe)
            if (pe[0] != 'P'.code.toByte() || pe[1] != 'E'.code.toByte() || pe[2] != 0.toByte() || pe[3] != 0.toByte()) return false
            val characteristics = (pe[PE_CHARACTERISTICS_AT].toInt() and 0xFF) or ((pe[PE_CHARACTERISTICS_AT + 1].toInt() and 0xFF) shl 8)
            (characteristics and IMAGE_FILE_DLL) == 0
        }
    }.getOrDefault(false)

private fun leInt(
    bytes: ByteArray,
    at: Int,
): Int =
    (bytes[at].toInt() and 0xFF) or
        ((bytes[at + 1].toInt() and 0xFF) shl 8) or
        ((bytes[at + 2].toInt() and 0xFF) shl 16) or
        ((bytes[at + 3].toInt() and 0xFF) shl 24)

internal fun windowsExeApp(
    name: String,
    guestPath: String,
): LinuxApp {
    val label = name.substringBeforeLast('.').ifEmpty { name }
    return LinuxApp(label, "fexproton run ${shellQuote(guestPath)}", terminal = false, id = label, wmClass = null, x86 = true)
}

@WorkerThread
internal fun appImageOf(file: File): AppImage? {
    val header = runCatching { file.inputStream().use { it.start(HEADER_SIZE) } }.getOrNull() ?: return null
    if (header.size < HEADER_SIZE || !header.has(ELF, at = 0) || !header.has(TYPE_2, at = TYPE_AT)) return null
    return AppImage(x86 = header[MACHINE_AT].toInt() in setOf(EM_386, EM_X86_64) && header[MACHINE_AT + 1].toInt() == 0)
}

private fun ByteArray.has(
    text: String,
    at: Int,
) = text.indices.all { this[at + it] == text[it].code.toByte() }

private fun InputStream.start(count: Int): ByteArray {
    val bytes = ByteArray(count)
    var length = 0
    while (length < count) {
        val read = read(bytes, length, count - length)
        if (read < 0) break
        length += read
    }
    return bytes.copyOf(length)
}

class AppImages(
    private val filesDir: File,
    private val home: File,
) {
    /** Android doesn't let an app run programs from shared storage. */
    @WorkerThread
    @Throws(IOException::class)
    fun program(
        guestPath: String,
        file: File,
        image: AppImage,
    ): LinuxApp {
        val inLinux = file.canonicalFile.startsWith(filesDir.canonicalFile)
        val path = if (inLinux) guestPath else "${Proot.GUEST_HOME}/$COPIES/${file.name}"
        val runs = if (inLinux) file else File(home, "$COPIES/${file.name}").also { copy(file, it) }
        if (!runs.canExecute() && !runs.setExecutable(true)) throw IOException("${file.name} can't be made a program")
        val name = file.nameWithoutExtension
        return LinuxApp(name, "env $RUN_WITHOUT_FUSE $ELECTRON_AS_ROOT ${shellQuote(path)}", terminal = false, id = name, wmClass = null, x86 = image.x86)
    }

    private fun copy(
        from: File,
        to: File,
    ) {
        if (to.length() == from.length() && to.lastModified() == from.lastModified()) return
        Files.createDirectories(to.parentFile!!.toPath())
        val partial = File(to.path + ".part")
        try {
            Files.copy(from.toPath(), partial.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            Files.move(partial.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            partial.delete()
        }
    }

    private companion object {
        const val COPIES = ".cache/omalauncher/appimages"
        const val RUN_WITHOUT_FUSE = "APPIMAGE_EXTRACT_AND_RUN=1"
        const val ELECTRON_AS_ROOT = "ELECTRON_DISABLE_SANDBOX=1"
    }
}
