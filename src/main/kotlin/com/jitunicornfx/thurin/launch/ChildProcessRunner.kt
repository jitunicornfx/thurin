package com.jitunicornfx.thurin.launch

import com.jitunicornfx.thurin.ExitCodes
import com.jitunicornfx.thurin.ThurinException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.streams.asSequence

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
        try {
            Runtime.getRuntime().addShutdownHook(hook)
        } catch (_: IllegalStateException) {
            // Asked to stop while the server was starting: no hook will run any more.
            terminate(process)
        }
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

    /**
     * Stops the whole process tree. Descendants are tracked individually: a launcher such as npx
     * can exit right away while the server it started ignores the request.
     */
    internal fun terminate(process: Process) {
        val root = process.toHandle()
        val tree = linkedSetOf(root)
        tree += root.descendants().asSequence()
        tree.toList().forEach { it.destroy() }
        if (awaitExit(tree)) return reap(process)

        tree.toList().forEach { tree += it.descendants().asSequence() }
        tree.filter { it.isAlive }.forEach { it.destroyForcibly() }
        awaitExit(tree)
        reap(process)
    }

    /** [Process] can lag briefly behind its [ProcessHandle] in noticing the exit. */
    private fun reap(process: Process) {
        try {
            process.waitFor(graceMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            // Only a wait: everything was already told to stop.
        }
    }

    /** Waits up to [graceMillis] for all of [processes]; true when none is left. */
    private fun awaitExit(processes: Collection<ProcessHandle>): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(graceMillis)
        while (processes.any { it.isAlive }) {
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(POLL_MILLIS)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return true
    }

    private companion object {
        const val POLL_MILLIS = 25L
    }
}
