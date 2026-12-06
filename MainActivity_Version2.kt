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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val ioExecutor: ExecutorService =
        Executors.newSingleThreadExecutor()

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
     * Enumerates PIDs visible through procfs. Android restricts procfs and
     * package visibility for ordinary apps, so this is not guaranteed to be a
     * device-wide process list. ActivityManager is used only if procfs yielded
     * no PIDs at all; its results are also subject to Android's visibility
     * restrictions.
     */
    private fun listRunningProcesses(): List<ProcessEntry> {
        val pids = readVisibleProcPids().ifEmpty {
            getSystemService(ActivityManager::class.java)
                ?.runningAppProcesses
                ?.mapNotNull { process -> process.pid.takeIf { it > 0 } }
                .orEmpty()
        }

        val systemCpuTicks =
            ProcReader.readSystemCpuTicks()?.total ?: 0L

        val entries = pids.distinct().map { pid ->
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

            ProcessEntry(
                pid = pid,
                processName = processName,
                packageName = applicationInfo?.packageName.orEmpty(),
                appName = appName,
                memoryKb = ProcReader.readRssKb(pid),
                cpuPercent = cpuPercent,
                status = "运行中",
                parentPid = stat?.parentPid ?: 0
            )
        }.sortedByDescending { it.memoryKb }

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
        // Package visibility can hide installed packages on Android 11+.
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
                    if (!RootManager.hasSuBinary()) {
                        Result.failure(
                            IllegalStateException(
                                "未检测到 su 可执行文件；当前不能确认 root 权限"
                            )
                        )
                    } else {
                        val killResult = RootManager.killProcess(entry.pid)
                        if (killResult.ok) {
                            Result.success(
                                "已结束 PID=${entry.pid} ${entry.processName}"
                            )
                        } else {
                            Result.failure(IllegalStateException(killResult.error))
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
