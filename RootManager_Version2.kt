package com.example.taskmanager

import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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

    private val streamReader = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "root-command-output").apply {
            isDaemon = true
        }
    }

    fun hasSuBinary(): Boolean = findSuBinary() != null

    /** Kill only if the PID still refers to the process observed by the UI. */
    fun killProcessIfUnchanged(
        pid: Int,
        expectedStartTimeTicks: Long
    ): ExecResult {
        if (pid <= 0) return invalidPidResult()
        if (expectedStartTimeTicks <= 0L) {
            return ExecResult(false, "", "无效的进程启动时间", -1)
        }

        // /proc/<pid>/stat's start time is field 22. After removing the
        // parenthesized comm field, it is field 20 in the remaining text.
        // Rechecking from the root shell narrows the PID-reuse race.
        val command = """
            stat_file=/proc/$pid/stat
            [ -r "${'$'}stat_file" ] || { echo '进程已退出' >&2; exit 3; }
            current_start=${'$'}(sed 's/^.*) //' "${'$'}stat_file" | awk '{print ${'$'}20}')
            [ "${'$'}current_start" = "$expectedStartTimeTicks" ] || { echo '进程已退出或 PID 已被复用' >&2; exit 4; }
            kill -9 $pid
        """.trimIndent()

        return executeRootCommand(command)
    }

    private fun findSuBinary(): String? {
        rootCandidates.firstOrNull { candidate ->
            val file = File(candidate)
            file.isFile && file.canExecute()
        }?.let { return it }

        val path = System.getenv("PATH").orEmpty()
        return path.split(File.pathSeparatorChar)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { directory -> File(directory, "su") }
            .firstOrNull { file -> file.isFile && file.canExecute() }
            ?.absolutePath
    }

    private fun invalidPidResult() = ExecResult(
        ok = false,
        output = "",
        error = "无效的 PID",
        exitCode = -1
    )

    private fun executeRootCommand(command: String): ExecResult {
        val suPath = findSuBinary()
            ?: return ExecResult(false, "", "未找到可执行的 su", -1)

        val process = try {
            ProcessBuilder(suPath, "-c", command).start()
        } catch (error: Exception) {
            return ExecResult(
                ok = false,
                output = "",
                error = error.message ?: "无法启动 su",
                exitCode = -1
            )
        }

        // Drain stdout and stderr concurrently so neither pipe can fill and
        // block su, and so waiting for interactive authorization is time-limited.
        val stdoutFuture = streamReader.submit<String> {
            process.inputStream.bufferedReader().use { it.readText() }
        }
        val stderrFuture = streamReader.submit<String> {
            process.errorStream.bufferedReader().use { it.readText() }
        }

        return try {
            if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroy()
                if (!process.waitFor(TERMINATION_GRACE_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(TERMINATION_GRACE_SECONDS, TimeUnit.SECONDS)
                }
                closeProcessStreams(process)
                stdoutFuture.cancel(true)
                stderrFuture.cancel(true)
                ExecResult(
                    ok = false,
                    output = "",
                    error = "执行超时（可能正在等待 su 授权）",
                    exitCode = -1
                )
            } else {
                val stdout = stdoutFuture.readCapturedOutput()
                val stderr = stderrFuture.readCapturedOutput()
                val output = listOf(stdout, stderr)
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                val exitCode = process.exitValue()

                ExecResult(
                    ok = exitCode == 0,
                    output = output,
                    error = if (exitCode == 0) {
                        ""
                    } else {
                        output.ifBlank { "命令退出码：$exitCode" }
                    },
                    exitCode = exitCode
                )
            }
        } catch (_: InterruptedException) {
            process.destroyForcibly()
            closeProcessStreams(process)
            stdoutFuture.cancel(true)
            stderrFuture.cancel(true)
            Thread.currentThread().interrupt()
            ExecResult(false, "", "命令执行被中断", -1)
        } catch (error: Exception) {
            process.destroyForcibly()
            closeProcessStreams(process)
            stdoutFuture.cancel(true)
            stderrFuture.cancel(true)
            ExecResult(
                ok = false,
                output = "",
                error = error.message ?: "读取命令输出失败",
                exitCode = -1
            )
        }
    }

    private fun java.util.concurrent.Future<String>.readCapturedOutput(): String =
        try {
            get(OUTPUT_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: ExecutionException) {
            ""
        } catch (_: TimeoutException) {
            cancel(true)
            "读取命令输出超时"
        }

    private fun closeProcessStreams(process: Process) {
        try {
            process.inputStream.close()
        } catch (_: Exception) {
            // Best-effort cleanup after termination.
        }
        try {
            process.errorStream.close()
        } catch (_: Exception) {
            // Best-effort cleanup after termination.
        }
        try {
            process.outputStream.close()
        } catch (_: Exception) {
            // Best-effort cleanup after termination.
        }
    }

    private const val COMMAND_TIMEOUT_SECONDS = 10L
    private const val TERMINATION_GRACE_SECONDS = 1L
    private const val OUTPUT_DRAIN_TIMEOUT_SECONDS = 1L
}
