package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.BaseCliktCommand
import com.github.ajalt.clikt.parameters.groups.OptionGroup
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.ConfigLocator
import com.jitunicornfx.thurin.config.McpConfigFile

class ConfigOptions : OptionGroup("Config files") {
    val claudeConfig by option("--claude-config", help = "Path to Claude Code's .claude.json (default: auto-detect).").path()
    val desktopConfig by option("--desktop-config", help = "Path to claude_desktop_config.json (default: auto-detect).").path()

    fun load(ctx: ThurinContext): List<McpConfigFile> =
        ConfigLocator(ctx).locate(claudeConfig, desktopConfig).map(McpConfigFile::load)
}

/**
 * Gets a credential from (in order) the positional argument, stdin with --stdin, or a hidden
 * prompt. A positional value works but triggers a warning, since it lands in shell history.
 */
internal fun BaseCliktCommand<*>.readCredential(ctx: ThurinContext, positional: String?, fromStdin: Boolean, prompt: String): String {
    val secret = when {
        positional != null && fromStdin -> throw ThurinException("give the credential either as an argument or with --stdin, not both")
        positional != null -> {
            echo(
                "warning: a credential passed as an argument can end up in shell history and process listings; " +
                    "prefer --stdin or the interactive prompt",
                err = true,
            )
            positional
        }
        fromStdin -> ctx.stdin().readBytes().toString(Charsets.UTF_8).removeSuffix("\n").removeSuffix("\r")
        else -> ctx.console.readSecret(prompt)?.let { chars -> String(chars).also { chars.fill(' ') } }
            ?: throw ThurinException("no credential given: pass it as an argument, pipe it with --stdin, or run in a terminal")
    }
    if (secret.isEmpty()) throw ThurinException("the credential is empty")
    return secret
}
