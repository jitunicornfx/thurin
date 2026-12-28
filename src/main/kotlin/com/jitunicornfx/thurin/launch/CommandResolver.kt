package com.jitunicornfx.thurin.launch

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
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
        return try {
            // Real files win over Microsoft Store aliases, whose placeholders may only open the Store.
            find(command, ::isExecutable) ?: if (windows) find(command, ::isStoreAlias) else null
        } catch (_: InvalidPathException) {
            null
        }
    }

    /**
     * Why `launch` would refuse to run [command] with [args], or null. A command that isn't found
     * now may be a batch file when Claude starts it, so its arguments are held to the same rule.
     */
    fun launchProblem(command: String, args: List<String>): String? {
        if (!windows) return null
        val exe = resolveOrNull(command)
        return if (exe == null || isBatchFile(exe)) EnvPolicy.batchArgProblem(args) else null
    }

    private fun find(command: String, accept: (Path) -> Boolean): Path? {
        val hasSeparator = command.contains('/') || (windows && command.contains('\\'))
        if (hasSeparator || Path(command).isAbsolute) {
            val p = cwd.resolve(command).normalize()
            return candidates(p).firstOrNull(accept)?.toAbsolutePath()
        }
        val pathVar = envVar("PATH") ?: return null
        val sep = if (windows) ';' else ':'
        for (dir in pathVar.split(sep)) {
            val d = dir.trim().removeSurrounding("\"")
            if (d.isEmpty()) continue // an empty entry means "current directory": never search it
            val base = runCatching { Path(d) }.getOrNull() ?: continue
            if (!base.isAbsolute) continue // relative PATH entries are a hijack risk
            candidates(base.resolve(command)).firstOrNull(accept)?.let { return it.toAbsolutePath() }
        }
        return null
    }

    private fun candidates(p: Path): List<Path> {
        val name = p.fileName?.toString() ?: return emptyList()
        if (!windows) return listOf(p)
        return if (extensions.any { name.uppercase().endsWith(it) }) listOf(p) else extensions.map { p.resolveSibling(name + it.lowercase()) }
    }

    private fun isExecutable(p: Path): Boolean =
        Files.isRegularFile(p) && (windows || Files.isExecutable(p))

    /** App execution aliases are reparse points Windows can start but Java can't open or follow. */
    private fun isStoreAlias(p: Path): Boolean = p.fileName.toString().endsWith(".exe", ignoreCase = true) && try {
        Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).let { it.isOther && !it.isDirectory }
    } catch (_: IOException) {
        false
    }

    companion object {
        fun isBatchFile(p: Path): Boolean {
            val n = p.fileName.toString().lowercase()
            return n.endsWith(".bat") || n.endsWith(".cmd")
        }
    }
}
