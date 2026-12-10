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

        var totalKb: Long? = null
        var availableKb: Long? = null
        var freeKb: Long? = null
        var buffersKb: Long? = null
        var cachedKb: Long? = null

        return try {
            file.useLines { lines ->
                lines.forEach { line ->
                    val value = line.valueAfterColon()?.toLongOrNull()?.coerceAtLeast(0L)
                    when {
                        line.startsWith("MemTotal:") -> totalKb = value
                        line.startsWith("MemAvailable:") -> availableKb = value
                        line.startsWith("MemFree:") -> freeKb = value
                        line.startsWith("Buffers:") -> buffersKb = value
                        line.startsWith("Cached:") -> cachedKb = value
                    }
                }
            }

            val total = totalKb ?: return 0L to 0L
            if (total <= 0L) return 0L to 0L

            // MemAvailable is the kernel's best estimate. On older kernels, use
            // the traditional free + buffers + cached approximation instead.
            val available = (availableKb ?: run {
                if (freeKb == null && buffersKb == null && cachedKb == null) {
                    return 0L to 0L
                }
                safeAdd(safeAdd(freeKb ?: 0L, buffersKb ?: 0L), cachedKb ?: 0L)
            }).coerceIn(0L, total)

            total to (total - available).coerceAtLeast(0L)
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
        val dataDir = try {
            context.dataDir
        } catch (_: Exception) {
            null
        }

        val cacheDirectories = mutableListOf<File>()
        try { cacheDirectories += context.cacheDir } catch (_: Exception) { }
        try { cacheDirectories += context.codeCacheDir } catch (_: Exception) { }
        try { cacheDirectories += context.externalCacheDirs.orEmpty().filterNotNull() } catch (_: Exception) { }
        try { context.externalCacheDir?.let(cacheDirectories::add) } catch (_: Exception) { }
        val uniqueCacheDirectories = cacheDirectories.distinctBy(::canonicalPath)
        val excludedCachePaths = uniqueCacheDirectories.map(::canonicalPath).distinct()

        // Scan dataDir once so databases, SharedPreferences, files, no-backup
        // data, and other app-owned files are included without counting nested
        // filesDir/noBackupFilesDir a second time. Cache folders are excluded
        // here and reported separately below.
        val appDataBytes = safeDirectorySize(dataDir, excludedCachePaths)

        // MainActivity performs stats collection on its IO executor. Traverse all
        // visible entries rather than silently truncating totals at an arbitrary
        // file-count limit.
        var appCacheBytes = 0L
        uniqueCacheDirectories.forEach { directory ->
            appCacheBytes = safeAdd(appCacheBytes, safeDirectorySize(directory, emptySet()))
        }

        val externalFilesDirectories = try {
            context.getExternalFilesDirs(null).filterNotNull()
        } catch (_: Exception) {
            emptyList()
        }
        externalFilesDirectories.forEach { directory ->
            appDataBytesAddTo(externalFilesDirectories, directory)
        }
        val externalAppDataBytes = externalFilesDirectories.fold(0L) { total, directory ->
            safeAdd(total, safeDirectorySize(directory, emptySet()))
        }
        val totalAppDataBytes = safeAdd(appDataBytes, externalAppDataBytes)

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
            appDataMb = bytesToMb(totalAppDataBytes),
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
        if (right <= 0L || left > Long.MAX_VALUE / right) Long.MAX_VALUE else left * right

    private fun canonicalPath(file: File): String =
        try { file.canonicalPath } catch (_: Exception) { file.absolutePath }

    private fun safeDirectorySize(directory: File?, excludedPaths: Set<String>): Long {
        if (directory == null) return 0L
        val rootExists = try { directory.exists() } catch (_: Exception) { false }
        if (!rootExists) return 0L

        var size = 0L
        val visitedPaths = HashSet<String>()
        val stack = ArrayDeque<File>()
        stack.addLast(directory)

        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val currentPath = canonicalPath(current)
            if (isExcluded(currentPath, excludedPaths) || !visitedPaths.add(currentPath)) continue

            val listing = try { current.listFiles() } catch (_: Exception) { null }
            if (listing == null) {
                val isFile = try { current.isFile } catch (_: Exception) { false }
                if (isFile) {
                    val length = try { current.length().coerceAtLeast(0L) } catch (_: Exception) { 0L }
                    size = safeAdd(size, length)
                }
            } else {
                for (entry in listing) {
                    val entryPath = canonicalPath(entry)
                    if (isExcluded(entryPath, excludedPaths)) continue
                    val isDirectory = try { entry.isDirectory } catch (_: Exception) { false }
                    if (isDirectory) {
                        stack.addLast(entry)
                    } else {
                        val isFile = try { entry.isFile } catch (_: Exception) { false }
                        if (isFile) {
                            val length = try { entry.length().coerceAtLeast(0L) } catch (_: Exception) { 0L }
                            size = safeAdd(size, length)
                        }
                    }
                }
            }
        }
        return size
    }

    private fun isExcluded(path: String, excludedPaths: Set<String>): Boolean =
        excludedPaths.any { excluded ->
            path == excluded || path.startsWith(if (excluded.endsWith(File.separator)) excluded else "$excluded${File.separator}")
        }

    private fun safeAdd(left: Long, right: Long): Long {
        val safeLeft = left.coerceAtLeast(0L)
        val safeRight = right.coerceAtLeast(0L)
        return if (safeLeft > Long.MAX_VALUE - safeRight) Long.MAX_VALUE else safeLeft + safeRight
    }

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
        if (elapsedSeconds <= 0.0) {
            previousNetwork = null
            return 0.0 to 0.0
        }

        if (rxBytes < previous.rxBytes || txBytes < previous.txBytes) {
            return 0.0 to 0.0
        }

        val rxDelta = rxBytes - previous.rxBytes
        val txDelta = txBytes - previous.txBytes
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

        if (previous == null) {
            previousCpuTicks = current
            return 0
        }

        if (current.total < 0L || current.idle < 0L ||
            current.total < previous.total || current.idle < previous.idle
        ) {
            previousCpuTicks = current
            return 0
        }

        val totalDelta = current.total - previous.total
        val idleDelta = current.idle - previous.idle
        if (totalDelta <= 0L) {
            previousCpuTicks = current
            return 0
        }

        previousCpuTicks = current
        val busyDelta = (totalDelta - idleDelta).coerceAtLeast(0L)
        return (busyDelta.toDouble() / totalDelta.toDouble() * 100.0)
            .toInt()
            .coerceIn(0, 100)
    }
}
