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
import java.util.concurrent.Future

class MainActivity : ComponentActivity() {

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val processStartTimes = IdentityHashMap<ProcessEntry, Long>()
    private val statsLock = Any()
    private var statsFuture: Future<*>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                TaskManagerScreen(
                    onRefresh = { callback -> refreshTaskData(callback) },
                    onRefreshStats = { callback -> refreshSystemStats(callback) },
                    onKill = { entry, callback -> killProcess(entry, callback) },
                    onLoadThreads = { entry, callback -> loadThreads(entry, callback) }
                )
            }
        }
    }

    override fun onDestroy() {
        synchronized(statsLock) {
            statsFuture?.cancel(true)
            statsFuture = null
        }
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshTaskData(onResult: (Result<TaskManagerUiState>) -> Unit) {
        try {
            ioExecutor.execute {
                val result = try {
                    Result.success(
                        TaskManagerUiState(
                            stats = SystemStatsProvider.collect(this),
                            processes = listRunningProcesses()
                        )
                    )
                } catch (error: Exception) {
                    Result.failure(error)
                }

                runOnUiThread {
                    try {
                        onResult(result)
                    } catch (_: Exception) {
                        // UI callback failure must not stop executor cleanup or retries.
                    }
                }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
        }
    }

    private fun refreshSystemStats(onResult: (Result<SystemStats>) -> Unit): () -> Unit {
        val future = try {
            ioExecutor.submit {
                val result = try {
                    Result.success(SystemStatsProvider.collect(this))
                } catch (error: Exception) {
                    Result.failure(error)
                }

                runOnUiThread {
                    try {
                        onResult(result)
                    } catch (_: Exception) {
                        // The UI may be canceled or destroyed while the callback executes.
                    } finally {
                        synchronized(statsLock) {
                            if (statsFuture?.isDone == true) statsFuture = null
                        }
                    }
                }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
            return {}
        }

        synchronized(statsLock) {
            statsFuture?.cancel(true)
            statsFuture = future
        }

        return {
            synchronized(statsLock) {
                if (statsFuture === future) {
                    statsFuture = null
                }
                // Only cancel the Future created for this invocation; an old
                // request's cancellation closure must not affect a newer request.
                future.cancel(true)
            }
        }
    }

    private fun listRunningProcesses(): List<ProcessEntry> {
        val activityManagerPids = getSystemService(ActivityManager::class.java)
            ?.runningAppProcesses
            ?.mapNotNull { it.pid.takeIf { pid -> pid > 0 } }
            .orEmpty()
        val pids = (readVisibleProcPids() + activityManagerPids).distinct()
        val systemCpuTicks = ProcReader.readSystemCpuTicks()?.total ?: 0L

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
            val cpuPercent = stat?.takeIf { it.startTimeTicks > 0L }?.let {
                ProcessCpuSampler.sample(
                    pid = pid,
                    processTicks = it.cpuTicks,
                    systemTotalTicks = systemCpuTicks,
                    processStartTimeTicks = it.startTimeTicks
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
            processStartTimes.clear()
            entriesWithIdentity.forEach { (entry, startTimeTicks) ->
                if (startTimeTicks != null) processStartTimes[entry] = startTimeTicks
            }
        }
        val entries = entriesWithIdentity.map { it.first }
        ProcessCpuSampler.retainPids(entries.mapTo(mutableSetOf()) { it.pid })
        return entries
    }

    private fun readVisibleProcPids(): List<Int> = try {
        File("/proc").listFiles().orEmpty()
            .mapNotNull { it.name.toIntOrNull() }
            .filter { it > 0 }
    } catch (_: Exception) {
        emptyList()
    }

    private fun readProcessName(pid: Int): String {
        val cmdlineName = try {
            File("/proc/$pid/cmdline").readText().substringBefore('\u0000').trim()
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
        val packagePattern = Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+$")
        return candidate.takeIf(packagePattern::matches)
    }

    private fun findApplicationInfo(packageName: String): ApplicationInfo? = try {
        packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: Exception) {
        null
    }

    private fun loadThreads(
        entry: ProcessEntry,
        onResult: (Result<ThreadReadResult>) -> Unit
    ) {
        try {
            ioExecutor.execute {
                val result: Result<ThreadReadResult> = try {
                    val expectedStartTime = synchronized(processStartTimes) {
                        processStartTimes[entry]
                    }
                    if (expectedStartTime == null) {
                        Result.failure(IllegalStateException("无法确认进程身份，请刷新列表后重试"))
                    } else if (ProcReader.readStat(entry.pid)?.startTimeTicks != expectedStartTime) {
                        Result.failure(IllegalStateException("进程已退出或 PID 已被复用，请刷新列表后重试"))
                    } else {
                        val threadResult = ProcReader.readThreads(entry.pid)
                        if (ProcReader.readStat(entry.pid)?.startTimeTicks != expectedStartTime) {
                            Result.failure(IllegalStateException("读取线程期间进程已退出或 PID 已被复用，请刷新列表后重试"))
                        } else {
                            Result.success(threadResult)
                        }
                    }
                } catch (error: Exception) {
                    Result.failure(error)
                }
                runOnUiThread { onResult(result) }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
        }
    }

    private fun killProcess(entry: ProcessEntry, onResult: (Result<String>) -> Unit) {
        try {
            ioExecutor.execute {
                val result = try {
                    val expectedStartTime = synchronized(processStartTimes) {
                        processStartTimes[entry]
                    }
                    if (expectedStartTime == null) {
                        Result.failure(IllegalStateException("无法确认该进程记录的身份，可能列表已刷新；请使用最新列表重试"))
                    } else if (ProcReader.readStat(entry.pid)?.startTimeTicks != expectedStartTime) {
                        Result.failure(IllegalStateException("进程已退出或 PID 已被复用，请刷新列表后重试"))
                    } else if (!RootManager.hasSuBinary()) {
                        Result.failure(IllegalStateException("未检测到 su 可执行文件；当前不能确认 root 权限"))
                    } else {
                        val killResult = RootManager.killProcessIfUnchanged(entry.pid, expectedStartTime)
                        if (killResult.ok) Result.success("已结束 PID=${entry.pid} ${entry.processName}")
                        else Result.failure(IllegalStateException(killResult.error))
                    }
                } catch (error: Exception) {
                    Result.failure(error)
                }
                runOnUiThread { onResult(result) }
            }
        } catch (error: Exception) {
            onResult(Result.failure(error))
        }
    }
}
