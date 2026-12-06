package com.example.taskmanager

import android.app.ActivityManager
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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

    private fun listRunningProcesses(): List<ProcessEntry> {
        val activityManager =
            getSystemService(ActivityManager::class.java)
                ?: return emptyList()

        val packageManager = packageManager
        val runningProcesses =
            activityManager.runningAppProcesses
                ?: return emptyList()

        val systemCpuTicks =
            ProcReader.readSystemCpuTicks()?.total
                ?: 0L

        val entries = runningProcesses
            .asSequence()
            .filter { it.pid > 0 }
            .mapNotNull { process ->
                val packageName =
                    process.pkgList?.firstOrNull()
                        ?: process.processName

                val appInfo = try {
                    packageManager.getApplicationInfo(
                        packageName,
                        PackageManager.GET_META_DATA
                    )
                } catch (_: Exception) {
                    null
                } ?: return@mapNotNull null

                val appName = try {
                    packageManager
                        .getApplicationLabel(appInfo)
                        .toString()
                } catch (_: Exception) {
                    process.processName
                }

                val stat = ProcReader.readStat(process.pid)

                val cpuPercent = if (stat != null) {
                    ProcessCpuSampler.sample(
                        pid = process.pid,
                        processTicks = stat.cpuTicks,
                        systemTotalTicks = systemCpuTicks
                    )
                } else {
                    0
                }

                ProcessEntry(
                    pid = process.pid,
                    processName = process.processName,
                    packageName = packageName,
                    appName = appName,
                    memoryKb = ProcReader.readRssKb(process.pid),
                    cpuPercent = cpuPercent,
                    status = "运行中",
                    parentPid = stat?.parentPid ?: 0
                )
            }
            .sortedByDescending { it.memoryKb }
            .toList()

        ProcessCpuSampler.retainPids(
            entries.mapTo(mutableSetOf()) { it.pid }
        )

        return entries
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
                            Result.failure(
                                IllegalStateException(killResult.error)
                            )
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
