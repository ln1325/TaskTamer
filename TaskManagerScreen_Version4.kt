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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
    onRefresh: (
        (TaskManagerUiState) -> Unit
    ) -> Unit,
    onKill: (
        ProcessEntry,
        (String) -> Unit
    ) -> Unit
) {
    var uiState by remember {
        mutableStateOf<TaskManagerUiState?>(null)
    }

    var loading by remember {
        mutableStateOf(false)
    }

    var status by remember {
        mutableStateOf("就绪")
    }

    var expandedPids by remember {
        mutableStateOf<Set<Int>>(emptySet())
    }

    LaunchedEffect(Unit) {
        loading = true

        onRefresh { state ->
            uiState = state
            loading = false
            status = "已加载"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("任务管理器")
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.SpaceBetween,
                verticalAlignment =
                    Alignment.CenterVertically
            ) {
                Text(
                    text = "系统概览",
                    fontWeight = FontWeight.Bold,
                    style =
                        MaterialTheme.typography.titleMedium
                )

                Button(
                    onClick = {
                        if (!loading) {
                            loading = true
                            status = "正在刷新"

                            onRefresh { state ->
                                uiState = state
                                loading = false
                                status = "已刷新"
                            }
                        }
                    },
                    enabled = !loading
                ) {
                    Text("刷新")
                }
            }

            Spacer(
                modifier = Modifier.height(12.dp)
            )

            if (!RootManager.hasSuBinary()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(
                            RoundedCornerShape(10.dp)
                        )
                        .background(
                            Color(0xFFFDE68A)
                        )
                        .padding(12.dp)
                ) {
                    Text(
                        text =
                            "未检测到 su 可执行文件。此版本仅支持系统概览与进程查看，不能确认是否可以强制结束任意进程。"
                    )
                }

                Spacer(
                    modifier = Modifier.height(12.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(
                            RoundedCornerShape(10.dp)
                        )
                        .background(
                            Color(0xFFDBEAFE)
                        )
                        .padding(12.dp)
                ) {
                    Text(
                        text =
                            "检测到 su 可执行文件。结束进程时仍需确认 su 授权是否已经通过。"
                    )
                }

                Spacer(
                    modifier = Modifier.height(12.dp)
                )
            }

            val state = uiState

            if (state != null) {
                StatsHeader(state.stats)

                Spacer(
                    modifier = Modifier.height(16.dp)
                )
            }

            if (loading) {
                CircularProgressIndicator()
            } else {
                Text(
                    text = status,
                    style =
                        MaterialTheme.typography.bodySmall
                )
            }

            Spacer(
                modifier = Modifier.height(12.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.SpaceBetween,
                verticalAlignment =
                    Alignment.CenterVertically
            ) {
                Text(
                    text = "进程",
                    fontWeight = FontWeight.Bold,
                    style =
                        MaterialTheme.typography.titleMedium
                )

                Text(
                    text =
                        "总数: ${state?.processes?.size ?: 0}",
                    style =
                        MaterialTheme.typography.bodySmall
                )
            }

            Spacer(
                modifier = Modifier.height(8.dp)
            )

            Card(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    ProcessHeader()
                    Divider()

                    val visibleProcesses = flattenProcessTree(
                        processes = state?.processes ?: emptyList(),
                        expandedPids = expandedPids
                    )

                    if (visibleProcesses.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment =
                                Alignment.Center
                        ) {
                            Text("暂无可见进程")
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(
                                    vertical = 8.dp
                                )
                        ) {
                            items(
                                items = visibleProcesses,
                                key = { process ->
                                    process.entry.pid
                                }
                            ) { process ->
                                ProcessRow(
                                    entry = process.entry,
                                    depth = process.depth,
                                    hasChildren = process.hasChildren,
                                    isExpanded = process.isExpanded,
                                    isBusy = loading,
                                    onToggle = {
                                        expandedPids =
                                            if (process.entry.pid in expandedPids) {
                                                expandedPids - process.entry.pid
                                            } else {
                                                expandedPids + process.entry.pid
                                            }
                                    },
                                    onKill = {
                                        if (!loading) {
                                            loading = true
                                            status =
                                                "正在结束进程"

                                            onKill(
                                                process.entry
                                            ) { result ->
                                                status = result

                                                if (
                                                    result.startsWith(
                                                        "已结束"
                                                    )
                                                ) {
                                                    status = "正在刷新进程列表"

                                                    onRefresh { refreshed ->
                                                        uiState = refreshed
                                                        loading = false
                                                    }
                                                } else {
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

private data class VisibleProcess(
    val entry: ProcessEntry,
    val depth: Int,
    val hasChildren: Boolean,
    val isExpanded: Boolean
)

/**
 * Builds a parent/child view from the available process entries.
 * Processes whose parent is not in the visible process list are shown as roots.
 * For parent cycles, one deterministic fallback root is selected per disconnected
 * component so collapsed descendants are not incorrectly promoted to the top level.
 */
private fun flattenProcessTree(
    processes: List<ProcessEntry>,
    expandedPids: Set<Int>
): List<VisibleProcess> {
    if (processes.isEmpty()) return emptyList()

    val entriesByPid = processes.associateBy { it.pid }
    val childrenByPid = processes
        .asSequence()
        .filter { entry ->
            entry.parentPid != entry.pid &&
                entriesByPid.containsKey(entry.parentPid)
        }
        .groupBy { it.parentPid }

    val roots = processes.filter { entry ->
        entry.parentPid <= 0 ||
            entry.parentPid == entry.pid ||
            !entriesByPid.containsKey(entry.parentPid)
    }

    // Mark all structurally reachable entries, regardless of expansion state.
    // This keeps descendants of collapsed roots from being mistaken for orphaned
    // processes and appended as top-level rows.
    val structurallyVisited = mutableSetOf<Int>()

    fun markSubtree(entry: ProcessEntry) {
        if (!structurallyVisited.add(entry.pid)) return
        childrenByPid[entry.pid].orEmpty().forEach(::markSubtree)
    }

    roots.forEach(::markSubtree)

    // Find cycles by following each process's parent chain. Choose a PID from
    // the cycle itself (rather than the first unvisited descendant in input
    // order) as the sole fallback root for that component.
    val fallbackRoots = mutableListOf<ProcessEntry>()
    val inspectedPids = mutableSetOf<Int>()

    processes.forEach { start ->
        if (start.pid in structurallyVisited || start.pid in inspectedPids) {
            return@forEach
        }

        val path = mutableListOf<ProcessEntry>()
        val pathIndexByPid = mutableMapOf<Int, Int>()
        var current: ProcessEntry? = start

        while (current != null &&
            current.pid !in structurallyVisited &&
            current.pid !in inspectedPids
        ) {
            val cycleStartIndex = pathIndexByPid[current.pid]
            if (cycleStartIndex != null) {
                val cycleRoot = path
                    .subList(cycleStartIndex, path.size)
                    .minByOrNull { it.pid }
                if (cycleRoot != null) {
                    fallbackRoots += cycleRoot
                }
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

    fun appendVisible(entry: ProcessEntry, depth: Int) {
        if (!displayedPids.add(entry.pid)) return

        val children = childrenByPid[entry.pid].orEmpty()
        val isExpanded = entry.pid in expandedPids

        flattened += VisibleProcess(
            entry = entry,
            depth = depth,
            hasChildren = children.isNotEmpty(),
            isExpanded = isExpanded
        )

        if (isExpanded) {
            children.forEach { child ->
                appendVisible(child, depth + 1)
            }
        }
    }

    (roots + fallbackRoots).forEach { root ->
        appendVisible(root, depth = 0)
    }

    return flattened
}

@Composable
private fun StatsHeader(stats: SystemStats) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement =
            Arrangement.spacedBy(8.dp)
    ) {
        MetricCard(
            title = "CPU",
            value =
                "${stats.cpuPercent}%",
            modifier = Modifier.weight(1f)
        )

        MetricCard(
            title = "内存",
            value =
                "${stats.usedRamMb}MB / ${stats.totalRamMb}MB",
            modifier = Modifier.weight(1f)
        )
    }

    Spacer(
        modifier = Modifier.height(8.dp)
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement =
            Arrangement.spacedBy(8.dp)
    ) {
        MetricCard(
            title = "磁盘",
            value =
                "${stats.diskUsedMb}MB / ${stats.diskTotalMb}MB",
            modifier = Modifier.weight(1f)
        )

        MetricCard(
            title = "网络",
            value =
                "↓ ${
                    "%.2f".format(
                        stats.networkRxMb
                    )
                }MB / ↑ ${
                    "%.2f".format(
                        stats.networkTxMb
                    )
                }MB",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MetricCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.labelMedium
            )

            Spacer(
                modifier = Modifier.height(8.dp)
            )

            Text(
                text = value,
                fontWeight = FontWeight.Bold,
                style =
                    MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
private fun ProcessHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 12.dp,
                vertical = 10.dp
            ),
        horizontalArrangement =
            Arrangement.SpaceBetween,
        verticalAlignment =
            Alignment.CenterVertically
    ) {
        Text(
            text = "名称",
            modifier = Modifier.weight(1.5f),
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "PID",
            modifier = Modifier.weight(0.7f),
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "CPU",
            modifier = Modifier.weight(0.7f),
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "内存",
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "操作",
            modifier = Modifier.weight(0.8f),
            fontWeight = FontWeight.Bold
        )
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
    onKill: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 12.dp,
                vertical = 10.dp
            ),
        horizontalArrangement =
            Arrangement.SpaceBetween,
        verticalAlignment =
            Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1.5f)
                .padding(start = (depth * 16).dp)
        ) {
            Row(
                verticalAlignment =
                    Alignment.CenterVertically
            ) {
                if (hasChildren) {
                    Text(
                        text = if (isExpanded) "▼" else "▶",
                        modifier = Modifier
                            .width(22.dp)
                            .clickable(onClick = onToggle),
                        color =
                            MaterialTheme.colorScheme.primary,
                        style =
                            MaterialTheme.typography.labelSmall
                    )
                } else {
                    Spacer(
                        modifier = Modifier.width(22.dp)
                    )
                }

                Text(
                    text = entry.appName,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = entry.processName,
                modifier = Modifier.padding(start = 22.dp),
                style =
                    MaterialTheme.typography.bodySmall
            )
        }

        Text(
            text = entry.pid.toString(),
            modifier = Modifier.weight(0.7f)
        )

        Text(
            text = "${entry.cpuPercent}%",
            modifier = Modifier.weight(0.7f)
        )

        Text(
            text = formatMemory(entry.memoryKb),
            modifier = Modifier.weight(1f)
        )

        Button(
            onClick = onKill,
            enabled =
                !isBusy && RootManager.hasSuBinary()
        ) {
            Text("结束")
        }
    }

    Divider()
}

private fun formatMemory(memoryKb: Long): String =
    if (memoryKb >= 1024L) {
        "${"%.1f".format(memoryKb / 1024.0)}MB"
    } else {
        "${memoryKb}KB"
    }
