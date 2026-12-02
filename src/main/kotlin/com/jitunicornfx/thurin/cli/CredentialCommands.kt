package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.jitunicornfx.thurin.BuildInfo
import com.jitunicornfx.thurin.CredentialNotFoundException
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.inspect.Inspector
import com.jitunicornfx.thurin.secrets.CredentialNames
import com.jitunicornfx.thurin.update.UpdateChecker

class AddCommand(private val ctx: ThurinContext) : CliktCommand(name = "add") {
    private val mcpName by argument("MCP_NAME", help = "MCP server name; used as the credential name prefix.")
    private val credential by argument("CREDENTIAL", help = "The secret. Omit it to be prompted, or use --stdin.").optional()
    private val fromStdin by option("--stdin", help = "Read the secret from standard input.").flag()

    override fun help(context: Context) = "Store a new credential and print its generated name (<mcp-name>-<uuid>)."

    override fun run() {
        val secret = readCredential(ctx, credential, fromStdin, "Credential for $mcpName: ")
        val name = CredentialNames.generate(mcpName)
        ctx.store.put(name, secret)
        if (ctx.store.get(name) != secret) throw ThurinException("verification failed for $name")
        echo(name)
    }
}

class SetCommand(private val ctx: ThurinContext) : CliktCommand(name = "set") {
    private val name by argument("CREDENTIAL_NAME")
    private val credential by argument("CREDENTIAL", help = "The new secret. Omit it to be prompted, or use --stdin.").optional()
    private val fromStdin by option("--stdin", help = "Read the secret from standard input.").flag()

    override fun help(context: Context) = "Replace the secret stored under an existing credential name."

    override fun run() {
        CredentialNames.requireValid(name)
        if (!ctx.store.exists(name)) throw CredentialNotFoundException(name)
        val secret = readCredential(ctx, credential, fromStdin, "New value for $name: ")
        ctx.store.put(name, secret)
        if (ctx.store.get(name) != secret) throw ThurinException("verification failed for $name")
        echo("Updated $name")
    }
}

class DeleteCommand(private val ctx: ThurinContext) : CliktCommand(name = "delete") {
    private val name by argument("CREDENTIAL_NAME")
    private val yes by option("--yes", "-y", help = "Delete without asking.").flag()
    private val configs by ConfigOptions()

    override fun help(context: Context) = "Delete a credential from the Credential Manager."

    override fun run() {
        CredentialNames.requireValid(name)
        val refs = Inspector({ ctx.store }, ctx.backupsDir).references(configs.load(ctx)).filter { it.credentialName == name }
        refs.forEach { echo("warning: still referenced by ${it.config.path} > ${it.server.label}", err = true) }
        if (!ctx.store.exists(name)) throw CredentialNotFoundException(name)
        if (!yes && !ctx.console.confirm("Delete $name from ${ctx.store.description}? This cannot be undone.")) {
            echo("Not deleted.", err = true)
            throw ProgramResult(1)
        }
        if (!ctx.store.delete(name)) throw CredentialNotFoundException(name)
        echo("Deleted $name")
    }
}

class UpdateCheckCommand(private val ctx: ThurinContext) : CliktCommand(name = "update-check") {
    override fun help(context: Context) = "Check GitHub for a newer thurin release now."

    override fun run() {
        val checker = UpdateChecker(ctx.releaseSource, ctx.thurinDir.resolve("update-check.json"), ctx.clock, BuildInfo.VERSION)
        val status = checker.check(force = true)
        when {
            status.latest == null -> {
                echo("Could not determine the latest release (offline or rate-limited). You have ${status.current}.", err = true)
                throw ProgramResult(1)
            }
            status.updateAvailable -> echo(checker.notice(status)!!)
            else -> echo("thurin ${status.current} is up to date.")
        }
    }
}
