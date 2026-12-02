package com.jitunicornfx.thurin.config

import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.ThurinContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries

enum class ConfigKind(val label: String) {
    CLAUDE_CODE("Claude Code"),
    CLAUDE_DESKTOP("Claude Desktop"),
}

data class ConfigTarget(val path: Path, val kind: ConfigKind)

/** Finds `~/.claude.json` and `claude_desktop_config.json` for the current OS. */
class ConfigLocator(private val ctx: ThurinContext) {
    fun claudeCodeCandidates(): List<Path> {
        val dir = ctx.envVar("CLAUDE_CONFIG_DIR")?.takeIf { it.isNotBlank() }
        return if (dir != null) listOf(Path(dir, ".claude.json")) else listOf(ctx.home.resolve(".claude.json"))
    }

    fun claudeDesktopCandidates(): List<Path> = when (ctx.os) {
        Os.WINDOWS -> buildList {
            val appData = ctx.envVar("APPDATA")?.let { Path(it) } ?: ctx.home.resolve("AppData/Roaming")
            add(appData.resolve("Claude/claude_desktop_config.json"))
            // Microsoft Store (MSIX) installs virtualize %APPDATA% under the package folder.
            val localAppData = ctx.envVar("LOCALAPPDATA")?.let { Path(it) } ?: ctx.home.resolve("AppData/Local")
            val packages = localAppData.resolve("Packages")
            if (packages.isDirectory()) {
                runCatching { packages.listDirectoryEntries("Claude_*") }.getOrDefault(emptyList())
                    .sorted()
                    .forEach { add(it.resolve("LocalCache/Roaming/Claude/claude_desktop_config.json")) }
            }
            // Newer Claude Desktop builds keep per-install data in %LOCALAPPDATA%\Claude-Data\claude_<id>\.
            val claudeData = localAppData.resolve("Claude-Data")
            if (claudeData.isDirectory()) {
                runCatching { claudeData.listDirectoryEntries("claude_*") }.getOrDefault(emptyList())
                    .filter { it.isDirectory() }
                    .sorted()
                    .forEach { add(it.resolve("claude_desktop_config.json")) }
            }
        }
        Os.MAC -> listOf(ctx.home.resolve("Library/Application Support/Claude/claude_desktop_config.json"))
        else -> {
            val xdg = ctx.envVar("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let { Path(it) } ?: ctx.home.resolve(".config")
            listOf(xdg.resolve("Claude/claude_desktop_config.json"))
        }
    }

    /**
     * Existing config files to work on. An override replaces auto-discovery for its kind and
     * must exist.
     */
    fun locate(claudeOverride: Path? = null, desktopOverride: Path? = null): List<ConfigTarget> {
        val code = claudeOverride?.let { listOf(it) } ?: claudeCodeCandidates()
        val desktop = desktopOverride?.let { listOf(it) } ?: claudeDesktopCandidates()
        listOfNotNull(claudeOverride, desktopOverride).forEach {
            if (!it.isRegularFile()) throw com.jitunicornfx.thurin.ThurinException("config file not found: $it")
        }
        val seen = mutableSetOf<Path>()
        return (code.map { ConfigTarget(it, ConfigKind.CLAUDE_CODE) } + desktop.map { ConfigTarget(it, ConfigKind.CLAUDE_DESKTOP) })
            .filter { it.path.isRegularFile() }
            .filter { seen.add(realPath(it.path)) }
    }

    private fun realPath(p: Path): Path = runCatching { p.toRealPath() }.getOrDefault(p.toAbsolutePath().normalize())

    companion object {
        fun exists(p: Path) = Files.isRegularFile(p)
    }
}
