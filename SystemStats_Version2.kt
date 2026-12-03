package com.example.taskmanager

import android.content.Context
import android.net.TrafficStats
import android.os.Environment
import android.os.StatFs
import java.io.File

data class SystemStats(
    val totalRamMb: Long,
    val usedRamMb: Long,
    val cpuPercent: Int,
    val diskTotalMb: Long,
    val diskUsedMb: Long,
    val networkRxMb: Double,
    val networkTxMb: Double
)

object SystemStatsProvider {

    private var previousCpuTicks: CpuTicks? = null

    @Synchronized
    fun collect(context: Context): SystemStats {
        val memory = readMemoryInfo()
        val disk = readDiskInfo()
        val network = readNetworkTraffic()
        val cpu = readCpuLoadEstimate()

        return SystemStats(
            totalRamMb =
                memory.first / 1024L,
            usedRamMb =
                memory.second / 1024L,
            cpuPercent = cpu,
            diskTotalMb = disk.first,
            diskUsedMb = disk.second,
            networkRxMb = network.first,
            networkTxMb = network.second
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
                            totalKb =
                                line
                                    .valueAfterColon()
                                    ?.toLongOrNull()
                                    ?: 0L

                        line.startsWith("MemAvailable:") ->
                            availableKb =
                                line
                                    .valueAfterColon()
                                    ?.toLongOrNull()
                                    ?: 0L
                    }
                }
            }

            val usedKb =
                (totalKb - availableKb)
                    .coerceAtLeast(0L)

            totalKb to usedKb
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun String.valueAfterColon(): String? =
        substringAfter(
            delimiter = ':',
            missingDelimiterValue = ""
        )
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull()

    private fun readDiskInfo(): Pair<Long, Long> {
        return try {
            val root =
                Environment.getRootDirectory()

            val statFs =
                StatFs(root.absolutePath)

            val totalBytes =
                statFs.blockCountLong *
                    statFs.blockSizeLong

            val usedBytes =
                (
                    totalBytes -
                        statFs.availableBytes
                    ).coerceAtLeast(0L)

            (
                totalBytes /
                    (1024L * 1024L)
                ) to (
                usedBytes /
                    (1024L * 1024L)
                )
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun readNetworkTraffic(): Pair<Double, Double> {
        val rxBytes =
            TrafficStats.getTotalRxBytes()

        val txBytes =
            TrafficStats.getTotalTxBytes()

        val rxMb =
            if (rxBytes >= 0L) {
                rxBytes / (1024.0 * 1024.0)
            } else {
                0.0
            }

        val txMb =
            if (txBytes >= 0L) {
                txBytes / (1024.0 * 1024.0)
            } else {
                0.0
            }

        return rxMb to txMb
    }

    private fun readCpuLoadEstimate(): Int {
        val current =
            ProcReader.readSystemCpuTicks()
                ?: return 0

        val previous =
            previousCpuTicks

        previousCpuTicks =
            current

        if (previous == null) {
            return 0
        }

        val totalDelta =
            current.total -
                previous.total

        val idleDelta =
            current.idle -
                previous.idle

        if (totalDelta <= 0L) {
            return 0
        }

        val busyDelta =
            (totalDelta - idleDelta)
                .coerceAtLeast(0L)

        return (
            busyDelta.toDouble() /
                totalDelta.toDouble() *
                100.0
            )
            .toInt()
            .coerceIn(0, 100)
    }
}