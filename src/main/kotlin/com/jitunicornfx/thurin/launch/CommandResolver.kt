package com.jitunicornfx.thurin.launch

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path

/**
 * Resolves a command to an absolute executable path, the way a shell would but without one.
 * Unlike CreateProcess, the current directory is never searched for bare names on Windows, and
 * only `.com/.exe/.bat/.cmd` extensions are considered regardless of PATHEXT.
 */
class CommandResolver(
    private val env: Map<String, String>,
    private val windows: Boolean,
    private val cwd: Path,
) {
    private fun envVar(name: String) =
        env[name] ?: if (windows) env.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value else null

    private val extensions: List<String> = if (windows) {
        val allowed = listOf(".COM", ".EXE", ".BAT", ".CMD")
        val fromEnv = envVar("PATHEXT")?.split(';')?.map { it.trim().uppercase() }?.filter { it in allowed }.orEmpty()
        fromEnv.ifEmpty { allowed }
    } else {
        emptyList()
    }

    fun resolveOrNull(command: String): Path? {
        if (command.isBlank() || command.contains('\u0000')) return null
        val hasSeparator = command.contains('/') || (windows && command.contains('\\'))
        if (hasSeparator || Path(command).isAbsolute) {
            val p = cwd.resolve(command).normalize()
            return candidates(p).firstOrNull(::isExecutable)?.toAbsolutePath()
        }
        val pathVar = envVar("PATH") ?: return null
        val sep = if (windows) ';' else ':'
        for (dir in pathVar.split(sep)) {
            val d = dir.trim().removeSurrounding("\"")
            if (d.isEmpty()) continue // an empty entry means "current directory": never search it
            val base = runCatching { Path(d) }.getOrNull() ?: continue
            if (!base.isAbsolute) continue // relative PATH entries are a hijack risk
            candidates(base.resolve(command)).firstOrNull(::isExecutable)?.let { return it.toAbsolutePath() }
        }
        return null
    }

    private fun candidates(p: Path): List<Path> {
        if (!windows) return listOf(p)
        val name = p.fileName.toString().uppercase()
        return if (extensions.any { name.endsWith(it) }) listOf(p) else extensions.map { p.resolveSibling(p.fileName.toString() + it.lowercase()) }
    }

    private fun isExecutable(p: Path): Boolean =
        Files.isRegularFile(p) && (windows || Files.isExecutable(p))

    companion object {
        fun isBatchFile(p: Path): Boolean {
            val n = p.fileName.toString().lowercase()
            return n.endsWith(".bat") || n.endsWith(".cmd")
        }
    }
}
