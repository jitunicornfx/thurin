package com.jitunicornfx.thurin.launch

import com.jitunicornfx.thurin.ExitCodes
import com.jitunicornfx.thurin.ThurinException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Runs the wrapped server. stdio is inherited so thurin never touches the MCP stream; when thurin
 * is asked to stop, the child (and its descendants) are terminated, gently first.
 */
class ChildProcessRunner(
    private val useWindowsJobObject: Boolean = false,
    private val configureIo: (ProcessBuilder) -> Unit = { it.inheritIO() },
    private val graceMillis: Long = 5_000,
) {
    fun run(command: List<String>, extraEnv: Map<String, String>): Int {
        if (useWindowsJobObject) WindowsJobObject.killChildrenWhenThisProcessExits()

        val builder = ProcessBuilder(command)
        builder.environment().putAll(extraEnv)
        configureIo(builder)

        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw ThurinException("could not start ${command.first()}: ${e.message}", ExitCodes.CANNOT_EXECUTE)
        }

        val hook = Thread({ terminate(process) }, "thurin-stop-child")
        Runtime.getRuntime().addShutdownHook(hook)
        val code = waitFor(process)
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (_: IllegalStateException) {
            // JVM is already shutting down; the hook does the cleanup.
        }
        return code
    }

    private fun waitFor(process: Process): Int {
        while (true) {
            try {
                return process.waitFor()
            } catch (_: InterruptedException) {
                // Keep waiting: thurin only exits once the child is gone.
            }
        }
    }

    internal fun terminate(process: Process) {
        if (!process.isAlive) return
        val descendants = process.descendants().toList()
        process.destroy()
        descendants.forEach { it.destroy() }
        try {
            if (!process.waitFor(graceMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                descendants.forEach { it.destroyForcibly() }
                process.waitFor(graceMillis, TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            process.destroyForcibly()
        }
    }
}
