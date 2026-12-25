package dev.omalauncher.linux

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.InputDevice
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

data class Rumble(
    val strong: Int,
    val weak: Int,
    val millis: Int,
    val effect: Int,
) {
    val silent get() = millis == 0 || (strong == 0 && weak == 0)

    companion object {
        const val SIZE = 8
        const val LONGEST_MS = 5000

        fun parse(record: ByteArray): Rumble {
            val fields = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val (strong, weak, millis, effect) = List(SIZE / Short.SIZE_BYTES) { fields.get(it).toInt() and 0xffff }
            return Rumble(amplitude(strong), amplitude(weak), millis.coerceAtMost(LONGEST_MS), effect)
        }

        private fun amplitude(magnitude: Int) = ((magnitude + 0xff) / 0x100).coerceAtMost(0xff)
    }
}

class PadRumble(
    context: Context,
    private val fifo: File,
) {
    @Suppress("DEPRECATION")
    private val phone = context.getSystemService(Vibrator::class.java)

    @Volatile
    var deviceId: Int? = null

    private var playing: Rumble? = null

    fun prepare() {
        fifo.parentFile?.mkdirs()
        fifo.delete()
        val fd =
            try {
                Os.mkfifo(fifo.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
                Os.open(fifo.path, OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0)
            } catch (e: ErrnoException) {
                Log.w(TAG, "no vibration", e)
                return
            }
        thread(name = "pad-rumble", isDaemon = true) { listen(FileInputStream(fd)) }
    }

    private fun listen(records: FileInputStream) {
        val record = ByteArray(Rumble.SIZE)
        try {
            while (records.read(record) == record.size) play(Rumble.parse(record))
        } catch (e: IOException) {
            Log.w(TAG, "vibration ended", e)
        }
    }

    private fun play(rumble: Rumble) {
        if (rumble.silent && playing?.effect != rumble.effect) return
        playing = rumble.takeUnless { it.silent }
        val device = deviceId?.let(InputDevice::getDevice)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device != null) return playOnMotors(device, rumble)
        @Suppress("DEPRECATION")
        val vibrator = if (device == null) phone else device.vibrator
        playOnOne(vibrator, rumble)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun playOnMotors(
        device: InputDevice,
        rumble: Rumble,
    ) {
        val motors = device.vibratorManager
        val ids = motors.vibratorIds
        if (ids.size < 2) return playOnOne(motors.defaultVibrator, rumble)
        motors.cancel()
        if (rumble.silent) return
        val both = CombinedVibration.startParallel()
        if (rumble.strong > 0) both.addVibrator(ids[0], VibrationEffect.createOneShot(rumble.millis.toLong(), rumble.strong))
        if (rumble.weak > 0) both.addVibrator(ids[1], VibrationEffect.createOneShot(rumble.millis.toLong(), rumble.weak))
        motors.vibrate(both.combine())
    }

    private fun playOnOne(
        vibrator: Vibrator,
        rumble: Rumble,
    ) {
        vibrator.cancel()
        if (rumble.silent || !vibrator.hasVibrator()) return
        val strength = if (vibrator.hasAmplitudeControl()) maxOf(rumble.strong, rumble.weak) else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(rumble.millis.toLong(), strength))
    }

    private companion object {
        const val TAG = "pad-rumble"
    }
}
