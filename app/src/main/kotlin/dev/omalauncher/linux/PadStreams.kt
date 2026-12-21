package dev.omalauncher.linux

import android.os.FileObserver
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import dev.omalauncher.storage.LauncherData
import java.io.File
import java.io.FileDescriptor

class PadStreams(
    private val streamsDir: File,
    private val inputDir: File,
) {
    private class Stream(
        val file: File,
        val fd: FileDescriptor,
        var full: Int = 0,
    )

    private val streams = mutableListOf<Stream>()
    private var observer: FileObserver? = null

    val active get() = synchronized(streams) { streams.isNotEmpty() }

    val streamsPath: String get() = streamsDir.canonicalPath

    fun prepare() {
        LauncherData.deleteTree(streamsDir)
        streamsDir.mkdirs()
        inputDir.mkdirs()
        val placeholder = File(inputDir, PLACEHOLDER)
        if (!placeholder.exists()) Os.mkfifo(placeholder.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        observer?.stopWatching()
        observer =
            object : FileObserver(streamsDir, CREATE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    path?.let { attach(File(streamsDir, it)) }
                }
            }.also { it.startWatching() }
    }

    private fun attach(file: File) {
        try {
            val fd = Os.open(file.path, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
            synchronized(streams) { streams += Stream(file, fd) }
        } catch (e: ErrnoException) {
            Log.w(TAG, "can't feed ${file.name}", e)
        }
    }

    fun send(
        records: ByteArray,
        length: Int,
    ) {
        if (length == 0) return
        synchronized(streams) {
            val gone = streams.filter { !write(it, records, length) }
            gone.forEach(::drop)
        }
    }

    private fun write(
        stream: Stream,
        records: ByteArray,
        length: Int,
    ): Boolean =
        try {
            Os.write(stream.fd, records, 0, length)
            stream.full = 0
            true
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.EAGAIN) ++stream.full < FULL_BEFORE_DROP else false
        }

    private fun drop(stream: Stream) {
        streams -= stream
        runCatching { Os.close(stream.fd) }
        stream.file.delete()
    }

    private companion object {
        const val TAG = "pad-streams"
        const val PLACEHOLDER = "event0"
        const val FULL_BEFORE_DROP = 200
    }
}
