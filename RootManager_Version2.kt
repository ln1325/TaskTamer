package com.example.taskmanager

import java.io.File
import java.util.concurrent.TimeUnit

 data class ExecResult(
    val ok: Boolean,
    val output: String,
    val error: String,
    val exitCode: Int
)

object RootManager {

    private val rootCandidates = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/sbin/su",
        "/system/bin/.ext/.su"
    )

    fun hasSuBinary(): Boolean =
        rootCandidates.any { candidate -> File(candidate).exists() }

    fun killProcess(pid: Int): ExecResult {
        if (pid <= 0) return invalidPidResult()
        return executeRootCommand("kill -9 $pid")
    }

    /** Kill only if the PID still refers to the process observed by the UI. */
    fun killProcessIfUnchanged(
        pid: Int,
        expectedStartTimeTicks: Long
    ): ExecResult {
        if (pid <= 0) return invalidPidResult()
        if (expectedStartTimeTicks <= 0L) {
            return ExecResult(false, "", "无效的进程启动时间", -1)
        }

        val command = """
            stat_file=/proc/$pid/stat
            [ -r \"\$stat_file\" ] || { echo '进程已退出'; exit 3; }
            current_start=\$(sed 's/^.*) //' \"\$stat_file\" | awk '{print \$20}')
            [ \"\$current_start\" = \"$expectedStartTimeTicks\" ] || { echo '进程已退出或 PID 已被复用'; exit 4; }
            kill -9 $pid
        """.trimIndent()

        return executeRootCommand(command)
    }

    private fun invalidPidResult() = ExecResult(
        ok = false,
        output = "",
        error = "无效的 PID",
        exitCode = -1
    )

    private fun executeRootCommand(command: String): ExecResult = try {
        val process = ProcessBuilder("su", "-c", command).start()
        val output = process.inputStream
            .bufferedReader()
            .use { it.readText() }

        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return ExecResult(false, output, "执行超时", -1)
        }

        val exitCode = process.exitValue()
        ExecResult(
            ok = exitCode == 0,
            output = output,
            error = if (exitCode == 0) "" else output.ifBlank {
                "命令退出码：$exitCode"
            },
            exitCode = exitCode
        )
    } catch (error: Exception) {
        ExecResult(
            ok = false,
            output = "",
            error = error.message ?: "无法执行 root 命令",
            exitCode = -1
        )
    }
}
