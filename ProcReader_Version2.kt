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

    /** Reads the thread records visible through /proc/<pid>/task. */
    @Throws(IOException::class)
    fun readThreads(pid: Int): ThreadReadResult {
        require(pid > 0) { "无效的 PID" }
        val taskDirectory = File("/proc/$pid/task")
        val taskDirectories = taskDirectory.listFiles()
            ?: throw IOException("无法读取线程目录，可能进程已退出或权限受限")

        var failedCount = 0
        val threads = taskDirectories.mapNotNull { threadDirectory ->
            val tid = threadDirectory.name.toIntOrNull() ?: return@mapNotNull null
            val statFile = File(threadDirectory, "stat")
            val stat = try {
                parseStat(statFile.readText())
            } catch (_: Exception) {
                // A thread can exit while the directory is being enumerated.
                failedCount++
                null
            } ?: run {
                failedCount++
                null
            }
            val name = try {
                File(threadDirectory, "comm").readText().trim()
            } catch (_: Exception) {
                ""
            }
            stat?.let {
                ThreadEntry(
                    tid = tid,
                    name = name.ifBlank { "线程 $tid" },
                    state = it.state,
                    cpuTicks = it.cpuTicks
                )
            }
        }.sortedBy { it.tid }

        return ThreadReadResult(threads, failedCount)
    }

    private fun parseStat(line: String): ProcStat? {
        val closingParen = line.lastIndexOf(')')
        if (closingParen < 0 || closingParen + 1 >= line.length) return null
        val fields = line.substring(closingParen + 1).trim().split(Regex("\\s+"))
        if (fields.size <= 19) return null
        return ProcStat(
            state = fields[0].firstOrNull() ?: '?',
            parentPid = fields[1].toIntOrNull() ?: 0,
            userTicks = fields[11].toLongOrNull() ?: 0L,
            systemTicks = fields[12].toLongOrNull() ?: 0L,
            startTimeTicks = fields[19].toLongOrNull() ?: 0L
        )
    }

    /** VmRSS 单位为 kB，统一以 KB 返回。 */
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
            val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (values.size < 4) return null

            // Linux guest and guest_nice ticks are already included in user/nice.
            val total = values.take(8).sum()
            CpuTicks(total, values[3] + (values.getOrNull(4) ?: 0L))
        } catch (_: Exception) {
            null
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
        val current = ProcessCpuSample(processTicks, systemTotalTicks, processStartTimeTicks)
        val previousSample = previous.put(pid, current) ?: return 0
        if (previousSample.processStartTimeTicks != processStartTimeTicks) return 0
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
