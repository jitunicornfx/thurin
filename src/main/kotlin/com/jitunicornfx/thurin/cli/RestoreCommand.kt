package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.BackupWriter
import com.jitunicornfx.thurin.migrate.BackupRestorer

class RestoreCommand(private val ctx: ThurinContext) : CliktCommand(name = "restore") {
    private val backup by argument("BACKUP", help = "Backup file to restore from (default: the newest one).").path().optional()
    private val dryRun by option("--dry-run", help = "Only report what would be restored.").flag()
    private val yes by option("--yes", "-y", help = "Restore without asking.").flag()

    override fun help(context: Context) =
        "Undo a migration: put the original MCP entries from a backup back, with their plaintext secrets."

    override fun run() {
        val file = backup ?: BackupWriter.list(ctx.backupsDir).lastOrNull() ?: throw ThurinException("no backups in ${ctx.backupsDir}")
        echo("Backup: $file")
        val plan = BackupRestorer.plan(file.toAbsolutePath())
        plan.warnings.forEach { echo("warning: $it", err = true) }
        if (plan.restores.isEmpty()) {
            echo("Nothing to restore: no thurin-wrapped entry differs from this backup.")
            return
        }
        plan.restores.forEach { restore ->
            echo("  ${restore.config.path}")
            restore.servers.forEach { echo("    ${it.label}") }
        }
        if (dryRun) {
            echo("Dry run: nothing was changed.")
            return
        }
        echo("Quit Claude Code and Claude Desktop first: they rewrite these files while running.", err = true)
        val count = plan.restores.sumOf { it.servers.size }
        if (!yes && !ctx.console.confirm("Put back $count original MCP entries? Their secrets will be in plaintext again.")) {
            echo("Nothing was changed. Use --yes to run without a prompt.", err = true)
            throw ProgramResult(1)
        }
        BackupRestorer.apply(plan) { echo("Restored $it") }
        echo("Done. The credentials are still in the Credential Manager; remove them with `thurin delete`.")
    }
}
