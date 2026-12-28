package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.jitunicornfx.thurin.CredentialNotFoundException
import com.jitunicornfx.thurin.ExitCodes
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.launch.CommandResolver
import com.jitunicornfx.thurin.launch.EnvPolicy
import com.jitunicornfx.thurin.migrate.Wrapper
import com.jitunicornfx.thurin.secrets.CredentialNames

/**
 * Starts an MCP server with secrets added to its environment. Writes nothing to stdout: the
 * child inherits stdin/stdout/stderr directly, and thurin exits with the child's exit code.
 */
class LaunchCommand(private val ctx: ThurinContext) : CliktCommand(name = "launch") {
    private val unhide by option(
        "--unhide", metavar = "VAR=CREDENTIAL",
        help = "Set environment variable VAR to the stored credential (repeatable).",
    ).multiple()
    private val command by argument("COMMAND", help = "The server command and its arguments, after `--`.").multiple(required = true)

    init {
        // Option parsing stops at the server command: nothing after it is ever read by thurin,
        // so a server's own flags (even one called --unhide) pass through untouched.
        context { allowInterspersedArgs = false }
    }

    override fun help(context: Context) =
        "Run an MCP server with credentials from the Credential Manager in its environment. " +
            "Usage: thurin launch [--unhide VAR=CREDENTIAL]... -- COMMAND [ARGS]..."

    override fun run() {
        val pairs = unhide.map { Wrapper.splitPair(it) ?: throw ThurinException("--unhide expects VAR=CREDENTIAL") }
        val seen = mutableSetOf<String>()
        pairs.forEach { (variable, cred) ->
            EnvPolicy.checkVariable(variable)
            CredentialNames.requireValid(cred)
            if (!seen.add(variable.uppercase())) throw ThurinException("$variable is given more than once")
        }
        EnvPolicy.checkNoNul(command)

        val windows = ctx.os == Os.WINDOWS
        val exe = CommandResolver(ctx.env, windows, ctx.cwd).resolveOrNull(command.first())
            ?: throw ThurinException("command not found: ${command.first()}", ExitCodes.COMMAND_NOT_FOUND)
        val args = command.drop(1).let { if (windows && CommandResolver.isBatchFile(exe)) EnvPolicy.quoteBatchArgs(it) else it }

        val secrets = if (pairs.isEmpty()) emptyMap() else pairs.associate { (variable, cred) ->
            val secret = ctx.store.get(cred) ?: throw CredentialNotFoundException(cred)
            if (secret.contains('\u0000')) throw ThurinException("credential $cred contains a NUL character and can't be an environment variable")
            variable to secret
        }

        val code = ctx.childRunner.run(listOf(exe.toString()) + args, secrets)
        if (code != 0) throw ProgramResult(code)
    }
}
