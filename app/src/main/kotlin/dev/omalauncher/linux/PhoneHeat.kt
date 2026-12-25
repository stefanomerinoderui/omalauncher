package dev.omalauncher.linux

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import dev.omalauncher.system.registerNotExported
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val TAG = "heat"

/** Android hides the CPU's and the GPU's temperature from apps; the battery's and how far the phone slows down it tells. */
class PhoneHeat(
    private val context: Context,
    runtimeDir: File,
) {
    private val file = File(runtimeDir, "omalauncher-heat")
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "phone-heat").apply { isDaemon = true } }
    private var throttling = PowerManager.THERMAL_STATUS_NONE
    private var batteryTenths: Int? = null

    fun start() {
        context.getSystemService(PowerManager::class.java).addThermalStatusListener(writer) { status ->
            throttling = status
            write()
        }
        context.registerNotExported(IntentFilter(Intent.ACTION_BATTERY_CHANGED)) { intent ->
            val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
            writer.execute {
                if (tenths == batteryTenths) return@execute
                batteryTenths = tenths
                write()
            }
        }
    }

    private fun write() {
        val next = File(file.path + ".new")
        try {
            next.writeText(heatText(throttling, batteryTenths))
            if (!next.renameTo(file)) Log.w(TAG, "cannot replace $file")
        } catch (e: IOException) {
            Log.w(TAG, "cannot write $file", e)
        }
    }
}

internal fun heatText(
    throttling: Int,
    batteryTenths: Int?,
): String =
    buildString {
        append("throttling ").append(throttling).append('\n')
        batteryTenths?.let { append("battery ").append(it / 10.0).append('\n') }
    }
