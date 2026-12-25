package dev.omalauncher.dbus

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.annotation.WorkerThread
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream

class LocalDBusSocket
    @WorkerThread
    constructor(
        file: File,
    ) : DBusSocket {
        private val socket = LocalSocket().apply { connect(LocalSocketAddress(file.path, LocalSocketAddress.Namespace.FILESYSTEM)) }

        override val input: InputStream = socket.inputStream
        override val output: OutputStream = socket.outputStream
        override val passesFds get() = true

        override fun receivedFiles(): List<File> = socket.ancillaryFileDescriptors.orEmpty().mapNotNull(::fileOf)

        private fun fileOf(fd: FileDescriptor): File? =
            try {
                ParcelFileDescriptor.dup(fd).use { File(Os.readlink("/proc/self/fd/${it.fd}")) }.takeIf { it.isAbsolute }
            } finally {
                Os.close(fd)
            }

        override fun close() {
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            socket.close()
        }
    }
