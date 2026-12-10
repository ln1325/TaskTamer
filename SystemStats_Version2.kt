package com.example.taskmanager

import android.content.Context
import android.net.TrafficStats
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.util.ArrayDeque

data class DiskUsageDetails(
    val totalMb: Long,
    val usedMb: Long,
    val availableMb: Long,
    val appDataMb: Long,
    val appCacheMb: Long,
    val externalTotalMb: Long,
    val externalAvailableMb: Long,
    val externalMounted: Boolean,
    val usagePercent: Int
)

data class SystemStats(
    val totalRamMb: Long,
    val usedRamMb: Long,
    val cpuPercent: Int,
    val diskTotalMb: Long,
    val diskUsedMb: Long,
    val networkRxMb: Double,
    val networkTxMb: Double,
    val cpuHistory: List<Int> = emptyList(),
    val diskAvailableMb: Long = 0L,
    val diskAppDataMb: Long = 0L,
    val diskAppCacheMb: Long = 0L,
    val diskUsagePercent: Int = 0,
    val externalDiskTotalMb: Long = 0L,
    val externalDiskAvailableMb: Long = 0L,
    val externalDiskMounted: Boolean = false
)

object SystemStatsProvider {

    private var previousCpuTicks: CpuTicks? = null
    private var previousNetwork: NetworkSnapshot? = null
    private val cpuHistory = ArrayDeque<Int>()

    private const val CPU_HISTORY_SIZE = 30
    private const val MB = 1024L * 1024L

    @Synchronized
    fun collect(context: Context): SystemStats {
        val memory = readMemoryInfo()
        val disk = readDiskUsage(context)
        val network = readNetworkRate()
        val cpu = readCpuLoadEstimate()

        while (cpuHistory.size >= CPU_HISTORY_SIZE) cpuHistory.removeFirst()
        cpuHistory.addLast(cpu)

        return SystemStats(
            totalRamMb = memory.first / 1024L,
            usedRamMb = memory.second / 1024L,
            cpuPercent = cpu,
            diskTotalMb = disk.totalMb,
            diskUsedMb = disk.usedMb,
            networkRxMb = network.first,
            networkTxMb = network.second,
            cpuHistory = cpuHistory.toList(),
            diskAvailableMb = disk.availableMb,
            diskAppDataMb = disk.appDataMb,
            diskAppCacheMb = disk.appCacheMb,
            diskUsagePercent = disk.usagePercent,
            externalDiskTotalMb = disk.externalTotalMb,
            externalDiskAvailableMb = disk.externalAvailableMb,
            externalDiskMounted = disk.externalMounted
        )
    }

    fun collectDiskDetails(context: Context): DiskUsageDetails = readDiskUsage(context)

    private fun readMemoryInfo(): Pair<Long, Long> {
        val file = File("/proc/meminfo")
        if (!file.exists()) return 0L to 0L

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

    private fun readDiskUsage(context: Context): DiskUsageDetails {
        val internal = readStatFs(Environment.getDataDirectory())
        val appDataBytes = safeDirectorySize(context.filesDir) + safeAdd(0L, 0L)
            .let { safeAdd(it, safeDirectorySize(context.noBackupFilesDir)) }
        val appCacheBytes = try {
            safeDirectorySize(context.cacheDir) + safeDirectorySize(context.externalCacheDir)
        } catch (_: Exception) {
            safeDirectorySize(context.cacheDir)
        }

        var externalTotal = 0L
        var externalAvailable = 0L
        var externalMounted = false
        try {
            val externalState = Environment.getExternalStorageState()
            externalMounted = externalState == Environment.MEDIA_MOUNTED ||
                externalState == Environment.MEDIA_MOUNTED_READ_ONLY
            if (externalMounted) {
                val externalDir = context.getExternalFilesDir(null)
                if (externalDir != null) {
                    val external = readStatFs(externalDir)
                    externalTotal = external.first
                    externalAvailable = external.third
                }
            }
        } catch (_: Exception) {
            externalMounted = false
        }

        val percent = if (internal.first > 0L) {
            (internal.second.toDouble() / internal.first.toDouble() * 100.0)
                .toInt().coerceIn(0, 100)
        } else 0

        return DiskUsageDetails(
            totalMb = bytesToMb(internal.first),
            usedMb = bytesToMb(internal.second),
            availableMb = bytesToMb(internal.third),
            appDataMb = bytesToMb(appDataBytes),
            appCacheMb = bytesToMb(appCacheBytes),
            externalTotalMb = bytesToMb(externalTotal),
            externalAvailableMb = bytesToMb(externalAvailable),
            externalMounted = externalMounted,
            usagePercent = percent
        )
    }

    private fun readStatFs(directory: File): Triple<Long, Long, Long> {
        return try {
            val statFs = StatFs(directory.absolutePath)
            val blockSize = statFs.blockSizeLong.coerceAtLeast(1L)
            val totalBlocks = statFs.blockCountLong.coerceAtLeast(0L)
            val availableBlocks = statFs.availableBlocksLong.coerceAtLeast(0L)
            val total = multiplySafely(totalBlocks, blockSize)
            val available = multiplySafely(availableBlocks, blockSize).coerceAtMost(total)
            val used = (total - available).coerceAtLeast(0L)
            Triple(total, used, available)
        } catch (_: Exception) {
            Triple(0L, 0L, 0L)
        }
    }

    private fun multiplySafely(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE / right) Long.MAX_VALUE else left * right

    private fun safeDirectorySize(directory: File?): Long {
        if (directory == null || !directory.exists()) return 0L
        var size = 0L
        val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<File, Boolean>())
        val stack = ArrayDeque<File>()
        var entriesVisited = 0
        stack.addLast(directory)

        while (stack.isNotEmpty() && entriesVisited < 50_000) {
            val current = stack.removeLast()
            if (!visited.add(current)) continue
            entriesVisited++
            val listing = try {
                current.listFiles()
            } catch (_: Exception) {
                null
            }
            if (listing == null) {
                if (current.isFile) {
                    val length = try { current.length().coerceAtLeast(0L) } catch (_: Exception) { 0L }
                    size = safeAdd(size, length)
                }
            } else {
                for (entry in listing) {
                    if (entry.isDirectory) {
                        stack.addLast(entry)
                    } else if (entry.isFile) {
                        val length = try { entry.length().coerceAtLeast(0L) } catch (_: Exception) { 0L }
                        size = safeAdd(size, length)
                    }
                }
            }
        }
        return size
    }

    private fun safeAdd(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right

    private fun bytesToMb(bytes: Long): Long =
        if (bytes <= 0L) 0L else bytes / MB

    private fun readNetworkRate(): Pair<Double, Double> {
        val rxBytes = TrafficStats.getTotalRxBytes()
        val txBytes = TrafficStats.getTotalTxBytes()
        val elapsedMillis = SystemClock.elapsedRealtime()

        if (rxBytes < 0L || txBytes < 0L) {
            previousNetwork = null
            return 0.0 to 0.0
        }

        val previous = previousNetwork
        previousNetwork = NetworkSnapshot(rxBytes, txBytes, elapsedMillis)
        if (previous == null) return 0.0 to 0.0

        val elapsedSeconds = (elapsedMillis - previous.elapsedMillis).toDouble() / 1000.0
        if (elapsedSeconds <= 0.0) return 0.0 to 0.0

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
        return (busyDelta.toDouble() / totalDelta.toDouble() * 100.0)
            .toInt()
            .coerceIn(0, 100)
    }
}
