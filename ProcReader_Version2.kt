package com.example.taskmanager

import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

data class ProcStat(
    val state: Char,
    val parentPid: Int,
    val userTicks: Long,
    val systemTicks: Long,
    val startTimeTicks: Long
) {
    val cpuTicks: Long get() = userTicks + systemTicks
}

data class CpuTicks(val total: Long, val idle: Long)

data class ThreadEntry(
    val tid: Int,
    val name: String,
    val state: Char,
    val cpuTicks: Long
)

data class ThreadReadResult(
    val threads: List<ThreadEntry>,
    val failedCount: Int
)

object ProcReader {

    fun readStat(pid: Int): ProcStat? {
        if (pid <= 0) return null
        return try {
            parseStat(File("/proc/$pid/stat").readText())
        } catch (_: Exception) {
            null
        }
    }

    @Throws(IOException::class)
    fun readThreads(pid: Int): ThreadReadResult {
        require(pid > 0) { "无效的 PID" }
        val taskDirectory = File("/proc/$pid/task")
        val taskDirectories = taskDirectory.listFiles()
            ?: throw IOException("无法读取线程目录，可能进程已退出或权限受限")

        var failedCount = 0
        val threads = taskDirectories.mapNotNull { threadDirectory ->
            val tid = threadDirectory.name.toIntOrNull() ?: return@mapNotNull null
            val stat = try {
                parseStat(File(threadDirectory, "stat").readText())
            } catch (_: Exception) {
                null
            }
            if (stat == null) {
                failedCount++
                return@mapNotNull null
            }

            val name = try {
                File(threadDirectory, "comm").readText().trim()
            } catch (_: Exception) {
                ""
            }
            ThreadEntry(
                tid = tid,
                name = name.ifBlank { "线程 $tid" },
                state = stat.state,
                cpuTicks = stat.cpuTicks
            )
        }.sortedBy { it.tid }

        return ThreadReadResult(threads, failedCount)
    }

    private fun parseStat(line: String): ProcStat? {
        val closingParen = line.lastIndexOf(')')
        if (closingParen < 0 || closingParen + 1 >= line.length) return null
        val fields = line.substring(closingParen + 1).trim().split(Regex("\\s+"))
        if (fields.size <= 19) return null

        val state = fields[0].firstOrNull() ?: return null
        val parentPid = fields[1].toIntOrNull() ?: return null
        val userTicks = fields[11].toLongOrNull() ?: return null
        val systemTicks = fields[12].toLongOrNull() ?: return null
        val startTimeTicks = fields[19].toLongOrNull()?.takeIf { it > 0L } ?: return null

        return ProcStat(
            state = state,
            parentPid = parentPid,
            userTicks = userTicks,
            systemTicks = systemTicks,
            startTimeTicks = startTimeTicks
        )
    }

    fun readRssKb(pid: Int): Long {
        if (pid <= 0) return 0L
        return try {
            val line = File("/proc/$pid/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }
            } ?: return 0L
            line.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun readSystemCpuTicks(): CpuTicks? {
        return try {
            val line = File("/proc/stat").useLines { lines ->
                lines.firstOrNull { it.startsWith("cpu ") }
            } ?: return null

            val values = line.trim().split(Regex("\\s+")).drop(1)
                .mapNotNull { it.toLongOrNull()?.coerceAtLeast(0L) }
            if (values.size < 4) return null

            var total = 0L
            values.take(8).forEach { value ->
                total = safeAdd(total, value)
            }

            // Linux /proc/stat fields:
            // idle=iostat field 4 (index 3), iowait=field 5 (index 4).
            // Idle time is defined consistently as idle + iowait.
            val idle = safeAdd(values[3], values.getOrNull(4) ?: 0L)
            CpuTicks(total, idle)
        } catch (_: Exception) {
            null
        }
    }

    private fun safeAdd(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right
}

object ProcessCpuSampler {
    private val previous = mutableMapOf<Int, ProcessCpuSample>()

    @Synchronized
    fun sample(
        pid: Int,
        processTicks: Long,
        systemTotalTicks: Long,
        processStartTimeTicks: Long
    ): Int {
        val current = ProcessCpuSample(processTicks, systemTotalTicks, processStartTimeTicks)
        val previousSample = previous.put(pid, current)
            ?: return 0

        if (previousSample.processStartTimeTicks != processStartTimeTicks ||
            processTicks < previousSample.processTicks ||
            systemTotalTicks < previousSample.systemTotalTicks
        ) {
            return 0
        }

        val processDelta = processTicks - previousSample.processTicks
        val systemDelta = systemTotalTicks - previousSample.systemTotalTicks
        if (processDelta <= 0L || systemDelta <= 0L) return 0

        return (processDelta.toDouble() / systemDelta.toDouble() * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    }

    @Synchronized
    fun retainPids(pids: Set<Int>) {
        previous.keys.retainAll(pids)
    }

    private data class ProcessCpuSample(
        val processTicks: Long,
        val systemTotalTicks: Long,
        val processStartTimeTicks: Long
    )
}
