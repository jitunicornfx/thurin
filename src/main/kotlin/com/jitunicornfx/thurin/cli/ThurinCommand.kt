package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.versionOption
import com.jitunicornfx.thurin.BuildInfo
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.update.UpdateChecker

/** Builds the full command tree. */
fun thurinCli(ctx: ThurinContext): CliktCommand = ThurinCommand(ctx).subcommands(
    MigrateSecretsCommand(ctx),
    RestoreCommand(ctx),
    LaunchCommand(ctx),
    HeadersCommand(ctx),
    InspectCommand(ctx),
    AddCommand(ctx),
    SetCommand(ctx),
    DeleteCommand(ctx),
    UpdateCheckCommand(ctx),
)

class ThurinCommand(private val ctx: ThurinContext) : CliktCommand(name = "thurin") {
    private val noUpdateCheck by option(
        "--no-update-check",
        help = "Don't check GitHub for a newer thurin release (also: THURIN_NO_UPDATE_CHECK=1).",
    ).flag()

    init {
        versionOption(BuildInfo.VERSION)
        context {
            // `@file` expansion would rewrite wrapped server args such as `@modelcontextprotocol/server-x`.
            readArgumentFile = null
        }
    }

    override fun help(context: Context) =
        "Keeps MCP server secrets in the OS Credential Manager instead of Claude's config files."

    override fun run() {
        val sub = currentContext.invokedSubcommand ?: return
        val interactive = sub.commandName in INTERACTIVE_COMMANDS
        if (!interactive || noUpdateCheck || !ctx.envVar("THURIN_NO_UPDATE_CHECK").isNullOrEmpty()) return
        currentContext.callOnClose {
            val checker = UpdateChecker(ctx.releaseSource, ctx.thurinDir.resolve("update-check.json"), ctx.clock, BuildInfo.VERSION)
            checker.notice(checker.check())?.let { echo(it, err = true) }
        }
    }

    companion object {
        /** `launch` and `headers` run under Claude and must stay silent and offline. */
        val INTERACTIVE_COMMANDS = setOf("migrate-secrets", "restore", "inspect", "add", "set", "delete")
    }
}
