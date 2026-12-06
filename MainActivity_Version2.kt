package com.example.taskmanager

import android.app.ActivityManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val ioExecutor: ExecutorService =
        Executors.newSingleThreadExecutor()

    // Bind identity to the exact ProcessEntry instance shown in the UI. A stale
    // row from a previous refresh has no mapping and is rejected (fail closed).
    private val processStartTimes = IdentityHashMap<ProcessEntry, Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val dark = isSystemInDarkTheme()

            MaterialTheme(
                colorScheme =
                    if (dark) darkColorScheme()
                    else lightColorScheme()
            ) {
                TaskManagerScreen(
                    onRefresh = { callback ->
                        refreshTaskData(callback)
                    },
                    onKill = { entry, callback ->
                        killProcess(entry, callback)
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshTaskData(
        onResult: (Result<TaskManagerUiState>) -> Unit
    ) {
        try {
            ioExecutor.execute {
                val result = try {
                    val stats = SystemStatsProvider.collect(this)
                    val processes = listRunningProcesses()
                    Result.success(
                        TaskManagerUiState(
                            stats = stats,
                            processes = processes
                        )
                    )
                } catch (error: Exception) {
                    Result.failure(error)
                }

                runOnUiThread {
                    onResult(result)
                }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
        }
    }

    /**
     * Combines procfs-visible PIDs with ActivityManager's app-process list.
     * Android may restrict both sources for ordinary apps; this remains a
     * best-effort list rather than a guarantee of all device processes.
     */
    private fun listRunningProcesses(): List<ProcessEntry> {
        val activityManagerPids =
            getSystemService(ActivityManager::class.java)
                ?.runningAppProcesses
                ?.mapNotNull { it.pid.takeIf { pid -> pid > 0 } }
                .orEmpty()
        val pids = (readVisibleProcPids() + activityManagerPids)
            .distinct()

        val systemCpuTicks =
            ProcReader.readSystemCpuTicks()?.total ?: 0L

        val entriesWithIdentity = pids.mapNotNull { pid ->
            val processName = readProcessName(pid)
            val stat = ProcReader.readStat(pid)
            val packageCandidate = packageCandidate(processName)
            val applicationInfo = packageCandidate?.let(::findApplicationInfo)
            val appName = applicationInfo?.let { info ->
                try {
                    packageManager.getApplicationLabel(info).toString()
                } catch (_: Exception) {
                    processName
                }
            } ?: processName

            val cpuPercent = stat?.let {
                ProcessCpuSampler.sample(
                    pid = pid,
                    processTicks = it.cpuTicks,
                    systemTotalTicks = systemCpuTicks
                )
            } ?: 0

            val entry = ProcessEntry(
                pid = pid,
                processName = processName,
                packageName = applicationInfo?.packageName.orEmpty(),
                appName = appName,
                memoryKb = ProcReader.readRssKb(pid),
                cpuPercent = cpuPercent,
                status = "运行中",
                parentPid = stat?.parentPid ?: 0
            )
            entry to stat?.startTimeTicks?.takeIf { it > 0L }
        }.sortedByDescending { it.first.memoryKb }

        synchronized(processStartTimes) {
            // Clear prior identities so stale entries cannot fall back to a
            // newly reused PID's start time. If an old row is tapped during a
            // refresh, absence from this map prevents termination.
            processStartTimes.clear()
            entriesWithIdentity.forEach { (entry, startTimeTicks) ->
                if (startTimeTicks != null) {
                    processStartTimes[entry] = startTimeTicks
                }
            }
        }

        val entries = entriesWithIdentity.map { it.first }
        ProcessCpuSampler.retainPids(entries.mapTo(mutableSetOf()) { it.pid })
        return entries
    }

    private fun readVisibleProcPids(): List<Int> = try {
        File("/proc").listFiles()
            .orEmpty()
            .mapNotNull { it.name.toIntOrNull() }
            .filter { it > 0 }
    } catch (_: Exception) {
        emptyList()
    }

    private fun readProcessName(pid: Int): String {
        val cmdlineName = try {
            File("/proc/$pid/cmdline")
                .readText()
                .substringBefore('\u0000')
                .trim()
        } catch (_: Exception) {
            ""
        }

        if (cmdlineName.isNotBlank()) return cmdlineName

        val commName = try {
            File("/proc/$pid/comm").readText().trim()
        } catch (_: Exception) {
            ""
        }

        return commName.ifBlank { "pid-$pid" }
    }

    private fun packageCandidate(processName: String): String? {
        val candidate = processName.substringBefore(':')
        val packagePattern =
            Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+$")
        return candidate.takeIf(packagePattern::matches)
    }

    private fun findApplicationInfo(packageName: String): ApplicationInfo? = try {
        packageManager.getApplicationInfo(
            packageName,
            PackageManager.GET_META_DATA
        )
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: Exception) {
        null
    }

    private fun killProcess(
        entry: ProcessEntry,
        onResult: (Result<String>) -> Unit
    ) {
        try {
            ioExecutor.execute {
                val result = try {
                    val expectedStartTime = synchronized(processStartTimes) {
                        processStartTimes[entry]
                    }

                    if (expectedStartTime == null) {
                        Result.failure(
                            IllegalStateException(
                                "无法确认该进程记录的身份，可能列表已刷新；请使用最新列表重试"
                            )
                        )
                    } else {
                        val currentStartTime =
                            ProcReader.readStat(entry.pid)?.startTimeTicks

                        if (currentStartTime != expectedStartTime) {
                            Result.failure(
                                IllegalStateException(
                                    "进程已退出或 PID 已被复用，请刷新列表后重试"
                                )
                            )
                        } else if (!RootManager.hasSuBinary()) {
                            Result.failure(
                                IllegalStateException(
                                    "未检测到 su 可执行文件；当前不能确认 root 权限"
                                )
                            )
                        } else {
                            val killResult = RootManager.killProcessIfUnchanged(
                                pid = entry.pid,
                                expectedStartTimeTicks = expectedStartTime
                            )
                            if (killResult.ok) {
                                Result.success(
                                    "已结束 PID=${entry.pid} ${entry.processName}"
                                )
                            } else {
                                Result.failure(
                                    IllegalStateException(killResult.error)
                                )
                            }
                        }
                    }
                } catch (error: Exception) {
                    Result.failure(error)
                }

                runOnUiThread {
                    onResult(result)
                }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
        }
    }
}
