package com.example.taskmanager

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskManagerScreen(
    onRefresh: ((TaskManagerUiState) -> Unit) -> Unit,
    onKill: (ProcessEntry, (String) -> Unit) -> Unit,
    onLoadThreads: (ProcessEntry, (List<ThreadEntry>) -> Unit) -> Unit
) {
    var uiState by remember { mutableStateOf<TaskManagerUiState?>(null) }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("就绪") }
    var selectedProcess by remember { mutableStateOf<ProcessEntry?>(null) }
    var threads by remember { mutableStateOf<List<ThreadEntry>>(emptyList()) }
    var threadsLoading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        loading = true
        onRefresh { state ->
            uiState = state
            loading = false
            status = "已加载"
        }
    }

    selectedProcess?.let { process ->
        ThreadDetailsDialog(
            process = process,
            threads = threads,
            loading = threadsLoading,
            onDismiss = { selectedProcess = null }
        )
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("任务管理器") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "系统概览",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
                Button(
                    onClick = {
                        loading = true
                        status = "正在刷新"
                        onRefresh { state ->
                            uiState = state
                            loading = false
                            status = "已刷新"
                        }
                    },
                    enabled = !loading
                ) { Text("刷新") }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (!RootManager.hasSuBinary()) {
                NoticeBox(
                    text = "未检测到 su 可执行文件。此版本仅支持系统概览与进程查看，不能确认是否可以强制结束任意进程。",
                    color = Color(0xFFFDE68A)
                )
            } else {
                NoticeBox(
                    text = "检测到 su 可执行文件。结束进程时仍需确认 su 授权是否已经通过。",
                    color = Color(0xFFDBEAFE)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            val state = uiState
            if (state != null) {
                StatsHeader(state.stats)
                Spacer(modifier = Modifier.height(16.dp))
            }

            if (loading) {
                CircularProgressIndicator()
            } else {
                Text(text = status, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "进程",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "总数: ${state?.processes?.size ?: 0}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    ProcessHeader()
                    Divider()
                    val processes = state?.processes ?: emptyList()
                    if (processes.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) { Text("暂无可见进程") }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(vertical = 8.dp)
                        ) {
                            items(items = processes, key = { it.pid }) { process ->
                                ProcessRow(
                                    entry = process,
                                    onDetails = {
                                        selectedProcess = process
                                        threads = emptyList()
                                        threadsLoading = true
                                        onLoadThreads(process) { result ->
                                            threads = result
                                            threadsLoading = false
                                        }
                                    },
                                    onKill = {
                                        loading = true
                                        status = "正在结束进程"
                                        onKill(process) { result ->
                                            status = result
                                            loading = false
                                            if (result.startsWith("已结束")) {
                                                loading = true
                                                onRefresh { refreshed ->
                                                    uiState = refreshed
                                                    loading = false
                                                }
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
private fun NoticeBox(text: String, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(color)
            .padding(12.dp)
    ) { Text(text = text) }
}

@Composable
private fun ThreadDetailsDialog(
    process: ProcessEntry,
    threads: List<ThreadEntry>,
    loading: Boolean,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("线程详情") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("${process.appName} · PID ${process.pid}")
                Spacer(modifier = Modifier.height(8.dp))
                when {
                    loading -> Box(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator() }
                    threads.isEmpty() -> Text("无法读取线程信息，进程可能已退出或系统限制了 /proc 访问。")
                    else -> {
                        Text("共 ${threads.size} 个线程", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(modifier = Modifier.height(280.dp)) {
                            items(items = threads, key = { it.tid }) { thread ->
                                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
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
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun StatsHeader(stats: SystemStats) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MetricCard("CPU", "${stats.cpuPercent}%", Modifier.weight(1f))
        MetricCard(
            "内存",
            "${stats.usedRamMb}MB / ${stats.totalRamMb}MB",
            Modifier.weight(1f)
        )
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MetricCard(
            "磁盘",
            "${stats.diskUsedMb}MB / ${stats.diskTotalMb}MB",
            Modifier.weight(1f)
        )
        MetricCard(
            "网络",
            "↓ ${"%.2f".format(stats.networkRxMb)}MB / ↑ ${"%.2f".format(stats.networkTxMb)}MB",
            Modifier.weight(1f)
        )
    }
}

@Composable
private fun MetricCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(text = title, style = MaterialTheme.typography.labelMedium)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = value,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
private fun ProcessHeader() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("名称", modifier = Modifier.weight(1.5f), fontWeight = FontWeight.Bold)
        Text("PID", modifier = Modifier.weight(0.7f), fontWeight = FontWeight.Bold)
        Text("CPU", modifier = Modifier.weight(0.7f), fontWeight = FontWeight.Bold)
        Text("内存", modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
        Text("操作", modifier = Modifier.weight(0.8f), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ProcessRow(
    entry: ProcessEntry,
    onDetails: () -> Unit,
    onKill: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1.5f).clickable(onClick = onDetails)
        ) {
            Text(text = entry.appName, fontWeight = FontWeight.Bold)
            Text(text = entry.processName, style = MaterialTheme.typography.bodySmall)
            Text(
                text = "查看线程详情",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelSmall
            )
        }
        Text(text = entry.pid.toString(), modifier = Modifier.weight(0.7f))
        Text(text = "${entry.cpuPercent}%", modifier = Modifier.weight(0.7f))
        Text(text = formatMemory(entry.memoryKb), modifier = Modifier.weight(1f))
        Button(onClick = onKill, enabled = RootManager.hasSuBinary()) { Text("结束") }
    }
    Divider()
}

private fun formatMemory(memoryKb: Long): String =
    if (memoryKb >= 1024L) {
        "${"%.1f".format(memoryKb / 1024.0)}MB"
    } else {
        "${memoryKb}KB"
    }
