package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.BackupWriter
import com.jitunicornfx.thurin.launch.CommandResolver
import com.jitunicornfx.thurin.migrate.EntryKind
import com.jitunicornfx.thurin.migrate.MigrationExecutor
import com.jitunicornfx.thurin.migrate.MigrationPlan
import com.jitunicornfx.thurin.migrate.MigrationPlanner
import com.jitunicornfx.thurin.migrate.MigrationResult
import com.jitunicornfx.thurin.migrate.Wrapper
import java.nio.file.Files
import java.nio.file.Path

class MigrateSecretsCommand(private val ctx: ThurinContext) : CliktCommand(name = "migrate-secrets") {
    private val dryRun by option("--dry-run", help = "Only report what would be migrated.").flag()
    private val yes by option("--yes", "-y", help = "Replace the entries without asking.").flag()
    private val excludes by option(
        "--exclude", metavar = "[SERVER:]VAR",
        help = "Leave this env var / header in place (repeatable).",
    ).multiple()
    private val thurinPath by option(
        "--thurin-path",
        help = "Absolute path of the installed thurin binary to write into the configs (default: this binary).",
    ).path()
    private val configs by ConfigOptions()

    override fun help(context: Context) =
        "Move credentials from mcpServers entries into the Credential Manager and wrap those entries with thurin."

    override fun run() {
        val files = configs.load(ctx)
        if (files.isEmpty()) {
            echo("No Claude config files were found.")
            return
        }
        echo("Scanning:")
        files.forEach { echo("  [${it.kind.label}] ${it.path}") }

        val resolver = CommandResolver(ctx.env, ctx.os == Os.WINDOWS, ctx.cwd)
        val plan = MigrationPlanner(excludes.toSet(), resolver::launchProblem).plan(files)
        plan.warnings.forEach { echo("warning: $it", err = true) }
        if (plan.isEmpty) {
            echo("No plaintext credentials to migrate.")
            return
        }
        printPlan(plan)

        if (dryRun) {
            echo("Dry run: nothing was stored or changed. Credential names are generated fresh on a real run.")
            return
        }

        val exe = resolveThurinPath()
        if (plan.entries.any { it.kind == EntryKind.HTTP } && !Wrapper.isQuotable(exe.toString().replace('\\', '/'))) {
            throw ThurinException("$exe has characters that aren't safe in a headersHelper command; move thurin to a simpler path")
        }
        echo("Quit Claude Code and Claude Desktop first: they rewrite these files while running.", err = true)
        val executor = MigrationExecutor(ctx.store, ctx.console, BackupWriter(ctx.backupsDir, ctx.clock), exe.toString()) { echo(it) }
        when (val result = executor.execute(plan, yes)) {
            is MigrationResult.Completed -> {
                result.written.forEach { echo("Updated $it") }
                echo("Done. Restart Claude, check the servers work, then delete the backup and run `thurin inspect`.")
            }
            MigrationResult.Declined -> {
                echo("Use --yes to run without a prompt.", err = true)
                throw ProgramResult(1)
            }
        }
    }

    private fun printPlan(plan: MigrationPlan) {
        val noun = if (plan.entries.size == 1) "entry" else "entries"
        echo("Found ${plan.secretCount} credential(s) in ${plan.entries.size} MCP $noun:")
        plan.entries.groupBy { it.config }.forEach { (config, entries) ->
            echo("  [${config.kind.label}] ${config.path}")
            entries.forEach { e ->
                echo("    ${e.server.label} (${e.kind.name.lowercase()})")
                e.secrets.forEach { s -> echo("      ${s.key} -> ${s.credentialName}") }
            }
        }
    }

    private fun resolveThurinPath(): Path {
        thurinPath?.let { p ->
            if (!p.isAbsolute || !Files.isRegularFile(p)) throw ThurinException("--thurin-path must be the absolute path of an existing file")
            return p.normalize()
        }
        return ctx.selfExecutable()
            ?: throw ThurinException("run migrate-secrets from the installed thurin binary, or pass --thurin-path <absolute path>")
    }
}
