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
        rootCandidates.any { candidate ->
            File(candidate).exists()
        }

    fun killProcess(pid: Int): ExecResult {
        if (pid <= 0) {
            return ExecResult(
                ok = false,
                output = "",
                error = "无效的 PID",
                exitCode = -1
            )
        }

        return try {
            val process = ProcessBuilder(
                "su",
                "-c",
                "kill -9 $pid"
            ).start()

            val output = process.inputStream
                .bufferedReader()
                .use { it.readText() }

            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()

                return ExecResult(
                    ok = false,
                    output = output,
                    error = "执行超时",
                    exitCode = -1
                )
            }

            val exitCode = process.exitValue()

            ExecResult(
                ok = exitCode == 0,
                output = output,
                error =
                    if (exitCode == 0) {
                        ""
                    } else {
                        output.ifBlank {
                            "命令退出码：$exitCode"
                        }
                    },
                exitCode = exitCode
            )
        } catch (error: Exception) {
            ExecResult(
                ok = false,
                output = "",
                error =
                    error.message
                        ?: "无法执行 root 命令",
                exitCode = -1
            )
        }
    }
}