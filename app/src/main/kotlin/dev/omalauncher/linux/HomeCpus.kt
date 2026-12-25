package dev.omalauncher.linux

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

internal class HomeCpus(
    capacities: List<Int>,
) {
    private val cpus = fastCpus(capacities)
    private val given = AtomicInteger()

    fun next(): Int? = if (cpus.isEmpty()) null else cpus[Math.floorMod(given.getAndIncrement(), cpus.size)]

    companion object {
        private const val ENOUGH_TO_SPARE_ONE = 4

        fun ofThisPhone(): HomeCpus = HomeCpus((0 until Runtime.getRuntime().availableProcessors()).map(::capacity))

        private fun capacity(cpu: Int): Int =
            runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpu_capacity").readText().trim().toInt() }.getOrDefault(0)

        internal fun fastCpus(capacities: List<Int>): List<Int> {
            val tiers = capacities.filter { it > 0 }.distinct().sortedDescending()
            val fastest = tiers.firstOrNull() ?: return emptyList()
            val spared = capacities.count { it == fastest } == 1 && capacities.size >= ENOUGH_TO_SPARE_ONE
            val tier = if (spared) tiers.getOrNull(1) ?: fastest else fastest
            return capacities.indices.filter { capacities[it] == tier }.reversed()
        }
    }
}
