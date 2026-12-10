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
    val cpuTicks: Long get() = safeAddCpuTicks(userTicks, systemTicks)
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
    val failedCount: Int,
    val invalidCount: Int = 0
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
        val taskDirectories = try {
            taskDirectory.listFiles()
        } catch (error: Exception) {
            throw IOException("无法读取线程目录，可能进程已退出或权限受限", error)
        } ?: throw IOException("无法读取线程目录，可能进程已退出或权限受限")

        var failedCount = 0
        var invalidCount = 0
        val threads = taskDirectories.mapNotNull { threadDirectory ->
            val tid = threadDirectory.name.toIntOrNull()?.takeIf { it > 0 }
            if (tid == null) {
                invalidCount++
                return@mapNotNull null
            }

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

        return ThreadReadResult(threads, failedCount, invalidCount)
    }

    private fun parseStat(line: String): ProcStat? {
        val closingParen = line.lastIndexOf(')')
        if (closingParen < 0 || closingParen + 1 >= line.length) return null
        val fields = line.substring(closingParen + 1).trim().split(Regex("\\s+"))
        if (fields.size <= 19) return null

        val state = fields[0].firstOrNull() ?: return null
        val parentPid = fields[1].toIntOrNull() ?: return null
        val userTicks = fields[11].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val systemTicks = fields[12].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val startTimeTicks = fields[19].toLongOrNull()?.takeIf { it > 0L } ?: return null

        return ProcStat(state, parentPid, userTicks, systemTicks, startTimeTicks)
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

            val tokens = line.trim().split(Regex("\\s+")).drop(1)

            // user, nice, system, idle, iowait are the critical fields.
            if (tokens.size < 5) return null

            val fields = Array<Long?>(10) { null }
            tokens.forEachIndexed { index, token ->
                if (index < fields.size) {
                    fields[index] = token.toLongOrNull()?.takeIf { it >= 0L }
                }
            }

            // Do not silently shift fields. Any invalid/missing critical field
            // makes the aggregate unusable.
            for (index in 0 until 5) {
                if (fields[index] == null) return null
            }

            var total = 0L
            for (index in 0 until 8) {
                total = safeAddCpuTicks(total, fields[index] ?: 0L)
            }

            val idle = safeAddCpuTicks(fields[3] ?: 0L, fields[4] ?: 0L)
            CpuTicks(total, idle)
        } catch (_: Exception) {
            null
        }
    }

    internal fun safeAddCpuTicks(left: Long, right: Long): Long {
        val safeLeft = left.coerceAtLeast(0L)
        val safeRight = right.coerceAtLeast(0L)
        return if (safeLeft > Long.MAX_VALUE - safeRight) {
            Long.MAX_VALUE
        } else {
            safeLeft + safeRight
        }
    }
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
        if (pid <= 0 || processTicks < 0L || systemTotalTicks < 0L) {
            previous.remove(pid)
            return 0
        }

        val current = ProcessCpuSample(processTicks, systemTotalTicks, processStartTimeTicks)
        val previousSample = previous[pid]
        if (previousSample == null) {
            previous[pid] = current
            return 0
        }

        if (previousSample.processStartTimeTicks != processStartTimeTicks ||
            processTicks < previousSample.processTicks ||
            systemTotalTicks < previousSample.systemTotalTicks
        ) {
            previous[pid] = current
            return 0
        }

        val processDelta = safeDelta(processTicks, previousSample.processTicks)
        val systemDelta = safeDelta(systemTotalTicks, previousSample.systemTotalTicks)
        previous[pid] = current
        if (processDelta <= 0L || systemDelta <= 0L) return 0

        return (processDelta.toDouble() / systemDelta.toDouble() * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    }

    private fun safeDelta(current: Long, previous: Long): Long {
        if (current < 0L || previous < 0L || current < previous) return 0L
        return current - previous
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
