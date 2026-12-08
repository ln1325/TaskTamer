package com.example.taskmanager

import android.content.Context
import android.net.TrafficStats
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.util.ArrayDeque

data class SystemStats(
    val totalRamMb: Long,
    val usedRamMb: Long,
    val cpuPercent: Int,
    val diskTotalMb: Long,
    val diskUsedMb: Long,
    val networkRxMb: Double,
    val networkTxMb: Double,
    val cpuHistory: List<Int> = emptyList()
)

object SystemStatsProvider {

    private var previousCpuTicks: CpuTicks? = null
    private var previousNetwork: NetworkSnapshot? = null
    private val cpuHistory = ArrayDeque<Int>()

    private const val CPU_HISTORY_SIZE = 30

    @Synchronized
    fun collect(context: Context): SystemStats {
        val memory = readMemoryInfo()
        val disk = readInternalStorageInfo()
        val network = readNetworkRate()
        val cpu = readCpuLoadEstimate()

        while (cpuHistory.size >= CPU_HISTORY_SIZE) {
            cpuHistory.removeFirst()
        }
        cpuHistory.addLast(cpu)

        return SystemStats(
            totalRamMb = memory.first / 1024L,
            usedRamMb = memory.second / 1024L,
            cpuPercent = cpu,
            diskTotalMb = disk.first,
            diskUsedMb = disk.second,
            networkRxMb = network.first,
            networkTxMb = network.second,
            cpuHistory = cpuHistory.toList()
        )
    }

    private fun readMemoryInfo(): Pair<Long, Long> {
        val file = File("/proc/meminfo")

        if (!file.exists()) {
            return 0L to 0L
        }

        var totalKb = 0L
        var availableKb = 0L

        return try {
            file.useLines { lines ->
                lines.forEach { line ->
                    when {
                        line.startsWith("MemTotal:") ->
                            totalKb = line.valueAfterColon()?.toLongOrNull() ?: 0L
                        line.startsWith("MemAvailable:") ->
                            availableKb = line.valueAfterColon()?.toLongOrNull() ?: 0L
                    }
                }
            }

            val usedKb = (totalKb - availableKb).coerceAtLeast(0L)
            totalKb to usedKb
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun String.valueAfterColon(): String? =
        substringAfter(delimiter = ':', missingDelimiterValue = "")
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull()

    private fun readInternalStorageInfo(): Pair<Long, Long> {
        return try {
            // Environment.getDataDirectory() points to Android's internal /data partition,
            // which better represents the user-visible internal storage than /system.
            val dataDirectory = Environment.getDataDirectory()
            val statFs = StatFs(dataDirectory.absolutePath)

            val totalBytes = statFs.blockCountLong * statFs.blockSizeLong
            val usedBytes = (totalBytes - statFs.availableBytes).coerceAtLeast(0L)

            (totalBytes / (1024L * 1024L)) to (usedBytes / (1024L * 1024L))
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun readNetworkRate(): Pair<Double, Double> {
        val rxBytes = TrafficStats.getTotalRxBytes()
        val txBytes = TrafficStats.getTotalTxBytes()
        val nowElapsedMillis = SystemClock.elapsedRealtime()

        if (rxBytes < 0L || txBytes < 0L) {
            previousNetwork = null
            return 0.0 to 0.0
        }

        val previous = previousNetwork
        previousNetwork = NetworkSnapshot(rxBytes, txBytes, nowElapsedMillis)

        if (previous == null) return 0.0 to 0.0

        val elapsedSeconds = (nowElapsedMillis - previous.elapsedMillis).toDouble() / 1000.0
        if (elapsedSeconds <= 0.0) return 0.0 to 0.0

        // Traffic counters normally only increase. A decrease means reboot/device reset.
        val rxDelta = (rxBytes - previous.rxBytes).coerceAtLeast(0L)
        val txDelta = (txBytes - previous.txBytes).coerceAtLeast(0L)

        val rxMbPerSecond = rxDelta.toDouble() / (1024.0 * 1024.0) / elapsedSeconds
        val txMbPerSecond = txDelta.toDouble() / (1024.0 * 1024.0) / elapsedSeconds

        return rxMbPerSecond to txMbPerSecond
    }

    private data class NetworkSnapshot(
        val rxBytes: Long,
        val txBytes: Long,
        val elapsedMillis: Long
    )

    private fun readCpuLoadEstimate(): Int {
        val current = ProcReader.readSystemCpuTicks() ?: return 0
        val previous = previousCpuTicks
        previousCpuTicks = current

        if (previous == null) return 0

        val totalDelta = current.total - previous.total
        val idleDelta = current.idle - previous.idle

        if (totalDelta <= 0L) return 0

        val busyDelta = (totalDelta - idleDelta).coerceAtLeast(0L)

        return (
            busyDelta.toDouble() /
                totalDelta.toDouble() *
                100.0
            )
            .toInt()
            .coerceIn(0, 100)
    }
}
