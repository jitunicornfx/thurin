package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.inspect.Inspector

class InspectCommand(private val ctx: ThurinContext) : CliktCommand(name = "inspect") {
    private val configs by ConfigOptions()

    override fun help(context: Context) =
        "Report unwrapped credentials, thurin entries whose credential is missing, and leftover migration backups. " +
            "Exits 1 if anything is found."

    override fun run() {
        val files = configs.load(ctx)
        if (files.isEmpty()) echo("No Claude config files were found.")
        files.forEach { echo("Checked [${it.kind.label}] ${it.path}") }

        val findings = Inspector({ ctx.store }, ctx.backupsDir).inspect(files)
        if (findings.isEmpty()) {
            echo("No problems found.")
            return
        }
        findings.forEach { echo("${it.severity.name.padEnd(8)}${it.location}: ${it.message}") }
        echo("${findings.size} problem(s) found.")
        throw ProgramResult(1)
    }
}
