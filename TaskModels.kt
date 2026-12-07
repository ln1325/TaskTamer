package com.example.taskmanager

data class ProcessEntry(
    val pid: Int,
    val processName: String,
    val packageName: String,
    val appName: String,
    val memoryKb: Long,
    val cpuPercent: Int,
    val status: String,
    val parentPid: Int
)

data class ThreadEntry(
    val tid: Int,
    val name: String,
    val state: Char,
    val cpuTicks: Long
)

data class TaskManagerUiState(
    val stats: SystemStats,
    val processes: List<ProcessEntry>
)
