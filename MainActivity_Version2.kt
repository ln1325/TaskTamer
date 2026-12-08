package com.example.taskmanager

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskManagerScreen(
    onRefresh: ((Result<TaskManagerUiState>) -> Unit) -> Unit,
    onRefreshStats: ((Result<SystemStats>) -> Unit) -> () -> Unit,
    onKill: (ProcessEntry, (Result<String>) -> Unit) -> Unit,
    onLoadThreads: (ProcessEntry, (Result<ThreadReadResult>) -> Unit) -> Unit
) {
    var uiState by remember { mutableStateOf<TaskManagerUiState?>(null) }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("就绪") }
    var expandedPids by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var selectedProcess by remember { mutableStateOf<ProcessEntry?>(null) }
    var threadResult by remember { mutableStateOf<Result<ThreadReadResult>?>(null) }
    var threadRequestId by remember { mutableStateOf(0) }

    fun handleRefreshResult(result: Result<TaskManagerUiState>, successStatus: String) {
        result.fold(
            onSuccess = { state ->
                uiState = state
                loading = false
                status = successStatus
            },
            onFailure = { error ->
                loading = false
                status = "刷新失败：${error.message ?: "未知错误"}"
            }
        )
    }

    fun refresh(successStatus: String) {
        try {
            onRefresh { result -> handleRefreshResult(result, successStatus) }
        } catch (error: Exception) {
            loading = false
            status = "刷新失败：${error.message ?: "未知错误"}"
        }
    }

    LaunchedEffect(Unit) {
        loading = true
        status = "正在加载"
        refresh("已加载")
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            try {
                val result = withTimeout(5_000) {
                    suspendCancellableCoroutine<Result<SystemStats>> { continuation ->
                        var cancelRequest: (() -> Unit)? = null
                        try {
                            cancelRequest = onRefreshStats { value ->
                                if (continuation.isActive) continuation.resume(value)
                            }
                        } catch (error: Exception) {
                            if (continuation.isActive) {
                                continuation.resume(Result.failure(error))
                            }
                        }
                        continuation.invokeOnCancellation {
                            try {
                                cancelRequest?.invoke()
                            } catch (_: Exception) {
                                // Cancellation must not interfere with UI cleanup.
                            }
                        }
                    }
                }

                result.fold(
                    onSuccess = { stats ->
                        val current = uiState
                        uiState = if (current == null) {
                            TaskManagerUiState(stats = stats, processes = emptyList())
                        } else {
                            current.copy(stats = stats)
                        }
                    },
                    onFailure = { error ->
                        if (!loading) {
                            status = "指标更新失败：${error.message ?: "未知错误"}"
                        }
                    }
                )
            } catch (error: TimeoutCancellationException) {
                if (!loading) status = "指标采样超时"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!loading) {
                    status = "指标更新失败：${error.message ?: "未知错误"}"
                }
            }
        }
    }

    selectedProcess?.let { process ->
        val result = threadResult
        AlertDialog(
            onDismissRequest = {
                threadRequestId += 1
                selectedProcess = null
            },
            title = { Text("线程详情") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("${process.appName} · PID ${process.pid}")
                    Spacer(Modifier.height(8.dp))
                    when {
                        result == null -> Box(
                            Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator() }
                        result.isFailure -> Text(
                            "读取线程失败：${result.exceptionOrNull()?.message ?: "进程已退出或系统限制访问"}"
                        )
                        else -> {
                            val readResult = result.getOrThrow()
                            if (readResult.threads.isEmpty()) {
                                Text("没有可显示的线程。")
                            } else {
                                Text("共 ${readResult.threads.size} 个线程", style = MaterialTheme.typography.bodySmall)
                                LazyColumn(Modifier.height(300.dp)) {
                                    items(readResult.threads, key = { it.tid }) { thread ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                            Text(thread.name, fontWeight = FontWeight.Bold)
                                            Text(
                                                "TID ${thread.tid} · 状态 ${thread.state} · CPU ticks ${thread.cpuTicks}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        Divider()
                                    }
                                }
                            }
                            if (readResult.failedCount > 0) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "注意：有 ${readResult.failedCount} 个线程读取失败，列表可能不完整。",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    threadRequestId += 1
                    selectedProcess = null
                }) { Text("关闭") }
            }
        )
    }

    Scaffold(topBar = { TopAppBar(title = { Text("任务管理器") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("系统概览", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = {
                        if (!loading) {
                            loading = true
                            status = "正在刷新"
                            refresh("已刷新")
                        }
                    },
                    enabled = !loading
                ) { Text("刷新") }
            }

            Spacer(Modifier.height(12.dp))
            RootAccessNotice()
            Spacer(Modifier.height(12.dp))

            val state = uiState
            if (state != null) {
                StatsHeader(state.stats)
                Spacer(Modifier.height(16.dp))
            }

            if (loading) CircularProgressIndicator() else Text(status, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("进程", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("总数: ${state?.processes?.size ?: 0}", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "进程来源：仅展示当前系统策略允许应用读取的进程，不保证覆盖设备上的全部进程；root/system 权限及 SELinux 策略会影响可见范围。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            Card(Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.fillMaxSize()) {
                    ProcessHeader()
                    Divider()
                    val visibleProcesses = flattenProcessTree(state?.processes.orEmpty(), expandedPids)
                    if (visibleProcesses.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) { Text("暂无可见进程") }
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp)) {
                            items(visibleProcesses, key = { it.entry.pid }) { process ->
                                ProcessRow(
                                    entry = process.entry,
                                    depth = process.depth,
                                    hasChildren = process.hasChildren,
                                    isExpanded = process.isExpanded,
                                    isBusy = loading,
                                    onToggle = {
                                        expandedPids = if (process.entry.pid in expandedPids) {
                                            expandedPids - process.entry.pid
                                        } else {
                                            expandedPids + process.entry.pid
                                        }
                                    },
                                    onDetails = {
                                        threadRequestId += 1
                                        val requestId = threadRequestId
                                        selectedProcess = process.entry
                                        threadResult = null
                                        try {
                                            onLoadThreads(process.entry) { result ->
                                                if (threadRequestId == requestId && selectedProcess === process.entry) {
                                                    threadResult = result
                                                }
                                            }
                                        } catch (error: Exception) {
                                            if (threadRequestId == requestId && selectedProcess === process.entry) {
                                                threadResult = Result.failure(error)
                                            }
                                        }
                                    },
                                    onKill = {
                                        if (!loading) {
                                            loading = true
                                            status = "正在结束进程"
                                            try {
                                                onKill(process.entry) { result ->
                                                    result.fold(
                                                        onSuccess = {
                                                            loading = true
                                                            status = "正在刷新进程列表"
                                                            refresh("已刷新进程列表")
                                                        },
                                                        onFailure = { error ->
                                                            loading = false
                                                            status = "结束失败：${error.message ?: "未知错误"}"
                                                        }
                                                    )
                                                }
                                            } catch (error: Exception) {
                                                loading = false
                                                status = "结束失败：${error.message ?: "未知错误"}"
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RootAccessNotice() {
    val hasSu = RootManager.hasSuBinary()
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (hasSu) Color(0xFFDBEAFE) else Color(0xFFFDE68A))
            .padding(12.dp)
    ) {
        Text(
            if (hasSu) "检测到 su 可执行文件。结束进程时仍需确认 su 授权是否已经通过。"
            else "未检测到 su 可执行文件。此版本仅支持系统概览与进程查看，不能确认是否可以强制结束任意进程。"
        )
    }
}

private data class VisibleProcess(val entry: ProcessEntry, val depth: Int, val hasChildren: Boolean, val isExpanded: Boolean)

private fun flattenProcessTree(processes: List<ProcessEntry>, expandedPids: Set<Int>): List<VisibleProcess> {
    if (processes.isEmpty()) return emptyList()
    val entriesByPid = processes.associateBy { it.pid }
    val childrenByPid = processes.asSequence()
        .filter { it.parentPid != it.pid && entriesByPid.containsKey(it.parentPid) }
        .groupBy { it.parentPid }
    val roots = processes.filter { it.parentPid <= 0 || it.parentPid == it.pid || !entriesByPid.containsKey(it.parentPid) }

    val structurallyVisited = mutableSetOf<Int>()
    val structuralStack = ArrayDeque<ProcessEntry>()
    roots.asReversed().forEach(structuralStack::addLast)
    while (structuralStack.isNotEmpty()) {
        val entry = structuralStack.removeLast()
        if (!structurallyVisited.add(entry.pid)) continue
        childrenByPid[entry.pid].orEmpty().asReversed().forEach(structuralStack::addLast)
    }

    val fallbackRoots = mutableListOf<ProcessEntry>()
    val inspectedPids = mutableSetOf<Int>()
    processes.forEach { start ->
        if (start.pid in structurallyVisited || start.pid in inspectedPids) return@forEach
        val path = mutableListOf<ProcessEntry>()
        val pathIndexByPid = mutableMapOf<Int, Int>()
        var current: ProcessEntry? = start
        while (current != null && current.pid !in structurallyVisited && current.pid !in inspectedPids) {
            val cycleStart = pathIndexByPid[current.pid]
            if (cycleStart != null) {
                path.subList(cycleStart, path.size).minByOrNull { it.pid }?.let(fallbackRoots::add)
                break
            }
            pathIndexByPid[current.pid] = path.size
            path += current
            current = entriesByPid[current.parentPid]
        }
        inspectedPids += path.map { it.pid }
    }

    val flattened = mutableListOf<VisibleProcess>()
    val displayedPids = mutableSetOf<Int>()
    (roots + fallbackRoots).forEach { root ->
        val stack = ArrayDeque<Pair<ProcessEntry, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            val (entry, depth) = stack.removeLast()
            if (!displayedPids.add(entry.pid)) continue
            val children = childrenByPid[entry.pid].orEmpty()
            val expanded = entry.pid in expandedPids
            flattened += VisibleProcess(entry, depth, children.isNotEmpty(), expanded)
            if (expanded) children.asReversed().forEach { stack.addLast(it to depth + 1) }
        }
    }
    return flattened
}

@Composable
private fun StatsHeader(stats: SystemStats) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricCard("内存", "${stats.usedRamMb}MB / ${stats.totalRamMb}MB", Modifier.weight(1f))
        MetricCard("系统数据分区", "${stats.diskUsedMb}MB / ${stats.diskTotalMb}MB", Modifier.weight(1f))
    }
    Spacer(Modifier.height(8.dp))
    CpuCurveChart(stats.cpuHistory, stats.cpuPercent, Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    MetricCard(
        "网络实时速度",
        "↓ ${"%.2f".format(stats.networkRxMb)}MB/s / ↑ ${"%.2f".format(stats.networkTxMb)}MB/s",
        Modifier.fillMaxWidth()
    )
}

@Composable
private fun MetricCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(8.dp))
            Text(value, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ProcessHeader() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("名称", Modifier.weight(1.5f), fontWeight = FontWeight.Bold)
        Text("PID", Modifier.weight(0.7f), fontWeight = FontWeight.Bold)
        Text("CPU", Modifier.weight(0.7f), fontWeight = FontWeight.Bold)
        Text("内存", Modifier.weight(1f), fontWeight = FontWeight.Bold)
        Text("操作", Modifier.weight(0.8f), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ProcessRow(
    entry: ProcessEntry,
    depth: Int,
    hasChildren: Boolean,
    isExpanded: Boolean,
    isBusy: Boolean,
    onToggle: () -> Unit,
    onDetails: () -> Unit,
    onKill: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1.5f).padding(start = (depth * 16).dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasChildren) {
                    Text(
                        if (isExpanded) "▼" else "▶",
                        Modifier.width(22.dp).clickable(onClick = onToggle),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall
                    )
                } else Spacer(Modifier.width(22.dp))
                Text(entry.appName, Modifier.clickable(onClick = onDetails), fontWeight = FontWeight.Bold)
            }
            Text(entry.processName, Modifier.padding(start = 22.dp).clickable(onClick = onDetails), style = MaterialTheme.typography.bodySmall)
            Text("查看线程详情", Modifier.padding(start = 22.dp).clickable(onClick = onDetails), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
        }
        Text(entry.pid.toString(), Modifier.weight(0.7f))
        Text("${entry.cpuPercent}%", Modifier.weight(0.7f))
        Text(formatMemory(entry.memoryKb), Modifier.weight(1f))
        Button(onClick = onKill, enabled = !isBusy && RootManager.hasSuBinary()) { Text("结束") }
    }
    Divider()
}

private fun formatMemory(memoryKb: Long): String =
    if (memoryKb >= 1024L) "${"%.1f".format(memoryKb / 1024.0)}MB" else "${memoryKb}KB"
