package dev.omalauncher.linux

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

private const val TAG = "audio"
private const val RATE = 48000
private const val FRAME_BYTES = 4
private const val BUFFER_MS = 200
private const val GAME_BUFFER_MS = 60

private const val MAX_BACKOFF_MS = 60_000L
private const val FAILED_START_MS = 5_000L
private const val KILLED = 128 + 9

internal fun pulseConfig(runtimeDir: String) =
    """
    load-module module-native-protocol-unix auth-anonymous=1 socket=$runtimeDir/pulse/native
    load-module module-pipe-sink file=$runtimeDir/audio.fifo format=s16le rate=$RATE channels=2 sink_name=android sink_properties=device.description=Android use_system_clock_for_timing=1
    load-module module-suspend-on-idle timeout=1
    set-default-sink android
    """.trimIndent() + "\n"

internal fun pulseArguments(config: String) =
    listOf("-n", "-F", config, "--daemonize=no", "--use-pid-file=no", "--exit-idle-time=-1", "--disable-shm=yes")

internal fun failedToStart(
    code: Int,
    ranMs: Long,
) = code != KILLED && ranMs < FAILED_START_MS

internal fun carryRemainder(
    buf: ByteArray,
    aligned: Int,
    remainder: Int,
): Int {
    if (remainder > 0) System.arraycopy(buf, aligned, buf, 0, remainder)
    return remainder
}

internal fun alignedFrameBytes(
    total: Int,
    frameBytes: Int = FRAME_BYTES,
): Int = total - total % frameBytes

/**
 * Plays guest audio: PulseAudio renders into a FIFO in the shared runtime dir
 * (module-pipe-sink) and we copy that stream into an AudioTrack.
 * Blocking AudioTrack writes pace the pipe, and so PulseAudio's clock.
 */
class AudioBridge(
    private val proot: Proot,
) {
    private val fifo = File(proot.runtimeDir, "audio.fifo")

    private val lock = Object()
    private var playing = false

    @Volatile
    private var lastData = 0L

    @Volatile
    var gameMode = false

    private var track: AudioTrack? = null
    private var trackForGame = false

    private fun currentTrack(): AudioTrack {
        val game = gameMode
        track?.let { if (trackForGame == game) return it else it.release() }
        playing = false
        trackForGame = game
        return newTrack(game).also { track = it }
    }

    private fun newTrack(game: Boolean): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val wanted = RATE * FRAME_BYTES * (if (game) GAME_BUFFER_MS else BUFFER_MS) / 1000
        return AudioTrack
            .Builder()
            .setPerformanceMode(if (game) AudioTrack.PERFORMANCE_MODE_LOW_LATENCY else AudioTrack.PERFORMANCE_MODE_NONE)
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(if (game) AudioAttributes.USAGE_GAME else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            ).setAudioFormat(
                AudioFormat
                    .Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            ).setBufferSizeInBytes(maxOf(minBuffer, wanted))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private var running = false
    private val runLock = Object()
    private var started = false

    fun start() {
        synchronized(runLock) {
            running = true
            runLock.notify()
        }
        if (started) return
        started = true
        File(proot.runtimeDir, "pulse").mkdirs()
        thread(name = "pulseaudio", isDaemon = true) { superviseDaemon() }
        thread(name = "audio-bridge", isDaemon = true) { pump() }
        thread(name = "audio-idle", isDaemon = true) { pauseWhenIdle() }
    }

    fun stop() = synchronized(runLock) { running = false }

    private fun superviseDaemon() {
        var backoff = 1000L
        var outside = proot.pulseAudio.canExecute()
        while (true) {
            synchronized(runLock) { while (!running) runLock.wait() }
            val started = SystemClock.elapsedRealtime()
            val code = runCatching { if (outside) runOutsideLinux() else runInLinux() }.getOrElse { -1 }
            val ranMs = SystemClock.elapsedRealtime() - started
            if (outside && failedToStart(code, ranMs)) {
                Log.w(TAG, "the launcher's own pulseaudio exited $code after $ranMs ms; using the one in Linux")
                outside = false
                continue
            }
            if (ranMs > MAX_BACKOFF_MS) backoff = 1000L
            Log.w(TAG, "pulseaudio exited $code; restarting in ${backoff / 1000} s")
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun runOutsideLinux(): Int {
        val config = writeConfig(proot.runtimeDir.path)
        return ProcessBuilder(listOf(proot.pulseAudio.path) + pulseArguments(config.path))
            .redirectErrorStream(true)
            .apply {
                environment().apply {
                    clear()
                    put("HOME", proot.hostFile(Proot.GUEST_HOME).path)
                    put("XDG_RUNTIME_DIR", proot.runtimeDir.path)
                    put("TMPDIR", proot.hostFile("/tmp").path)
                }
            }.run(::logLine)
    }

    private fun runInLinux(): Int {
        writeConfig(Proot.GUEST_RUNTIME_DIR)
        return proot.run("exec pulseaudio ${pulseArguments(GUEST_CONFIG).joinToString(" ")}", onLine = ::logLine)
    }

    private fun writeConfig(runtimeDir: String): File = proot.hostFile(GUEST_CONFIG).apply { writeText(pulseConfig(runtimeDir)) }

    private fun logLine(line: String) {
        Log.i(TAG, "[pulseaudio] $line")
    }

    /** Copies the sink's FIFO into the track; PulseAudio (re)creates the FIFO when it loads the sink. */
    private fun pump() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ByteArray(RATE * FRAME_BYTES / 50)
        while (true) {
            if (!fifo.exists()) {
                Thread.sleep(500)
                continue
            }
            try {
                // Opening a FIFO for reading blocks until PulseAudio opens it for writing.
                fifo.inputStream().use { input ->
                    var carry = 0
                    while (true) {
                        val n = input.read(buf, carry, buf.size - carry)
                        if (n < 0) break
                        if (n == 0) continue
                        val total = carry + n
                        val aligned = alignedFrameBytes(total)
                        lastData = SystemClock.uptimeMillis()
                        if (aligned > 0) {
                            val track =
                                synchronized(lock) {
                                    val current = currentTrack()
                                    if (!playing) {
                                        current.play()
                                        playing = true
                                        lock.notify()
                                    }
                                    current
                                }
                            track.write(buf, 0, aligned)
                            noteUnderruns(track)
                        }
                        carry = carryRemainder(buf, aligned, total - aligned)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "audio pipe failed", e)
                Thread.sleep(1000)
            }
        }
    }

    private var underruns = 0

    private fun noteUnderruns(track: AudioTrack) {
        val count = track.underrunCount
        if (count == underruns) return
        Log.w(TAG, "underrun $count (+${count - underruns})")
        underruns = count
    }

    private fun pauseWhenIdle() {
        while (true) {
            synchronized(lock) { while (!playing) lock.wait() }
            Thread.sleep(500)
            synchronized(lock) {
                if (playing && SystemClock.uptimeMillis() - lastData > 1000) {
                    track?.pause()
                    playing = false
                }
            }
        }
    }

    private companion object {
        const val GUEST_CONFIG = "/tmp/pulse.pa"
    }
}
