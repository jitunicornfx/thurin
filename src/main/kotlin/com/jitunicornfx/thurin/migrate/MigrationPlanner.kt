package com.jitunicornfx.thurin.migrate

import com.jitunicornfx.thurin.config.ConfigKind
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.config.ServerRef
import com.jitunicornfx.thurin.launch.EnvPolicy
import com.jitunicornfx.thurin.secrets.CredentialNames
import com.jitunicornfx.thurin.secrets.SecretDetector
import com.jitunicornfx.thurin.store.secretSizeProblem

enum class EntryKind { STDIO, HTTP }

/** One value to move. [value] is the secret: never print it. */
class PlannedSecret(val key: String, val value: String, val credentialName: String) {
    override fun toString() = "PlannedSecret(key=$key, credentialName=$credentialName)"
}

data class PlannedEntry(
    val config: McpConfigFile,
    val server: ServerRef,
    val kind: EntryKind,
    val secrets: List<PlannedSecret>,
)

data class MigrationPlan(val configs: List<McpConfigFile>, val entries: List<PlannedEntry>, val warnings: List<String>) {
    val secretCount: Int get() = entries.sumOf { it.secrets.size }
    val isEmpty: Boolean get() = entries.isEmpty()
}

/**
 * Finds credentials in `mcpServers` entries. [excludes] holds `VAR` or `server:VAR` patterns
 * the user chose to keep in place. Anything `launch` or `headers` would later refuse is left as it
 * is, with a warning, so a migration never breaks a working server.
 *
 * [commandProblem] says why `launch` would refuse a server command, or returns null.
 */
class MigrationPlanner(
    private val excludes: Set<String> = emptySet(),
    private val commandProblem: (command: String, args: List<String>) -> String? = { _, _ -> null },
    private val nameGenerator: (String) -> String = CredentialNames::generate,
) {
    fun plan(configs: List<McpConfigFile>): MigrationPlan {
        val entries = mutableListOf<PlannedEntry>()
        val warnings = mutableListOf<String>()
        for (config in configs) for (server in config.servers()) {
            val warn = { message: String -> warnings += "${config.path} > ${server.label}: $message" }
            val planned = if (McpEntry.isHttp(server.entry)) planHttp(config, server, warn) else planStdio(config, server, warn)
            if (planned != null) entries += planned
        }
        return MigrationPlan(configs, entries, warnings)
    }

    private fun planHttp(config: McpConfigFile, server: ServerRef, warn: (String) -> Unit): PlannedEntry? {
        val e = server.entry
        McpEntry.url(e)?.let(SecretDetector::secretLookingUrlParts)?.forEach {
            warn("the url carries a secret ($it); thurin can't migrate it")
        }
        val candidates = candidates(server, McpEntry.headers(e))
        if (candidates.isEmpty()) return null
        if (config.kind == ConfigKind.CLAUDE_DESKTOP) {
            warn("http headers can only be wrapped in Claude Code's .claude.json (headersHelper); skipped")
            return null
        }
        val helper = McpEntry.headersHelper(e)
        val existing = helper?.let(Wrapper::parseHeadersHelper)
        if (helper != null && existing == null) {
            warn("already has a non-thurin headersHelper; skipped")
            return null
        }
        if (existing != null && !Wrapper.canRender(existing)) {
            warn("its headersHelper contains characters thurin can't quote safely; skipped")
            return null
        }
        val used = existing?.headers.orEmpty().map { it.first.uppercase() }.toMutableSet()
        return entry(config, server, EntryKind.HTTP, candidates, warn) { name, value ->
            when {
                !Wrapper.isSafeHeaderName(name) -> "the header name has characters that aren't safe in a shell command"
                value.any { it == '\r' || it == '\n' } -> "the value contains a line break"
                !used.add(name.uppercase()) -> "the header is set more than once"
                else -> null
            }
        }
    }

    private fun planStdio(config: McpConfigFile, server: ServerRef, warn: (String) -> Unit): PlannedEntry? {
        val e = server.entry
        val command = McpEntry.command(e) ?: return null
        val args = McpEntry.args(e)
        val wrapped = if (Wrapper.isThurinCommand(command)) Wrapper.parseLaunchArgs(args) else null
        if (Wrapper.isThurinCommand(command) && wrapped == null) {
            warn("thurin entry is malformed; skipped")
            return null
        }
        val target = wrapped?.target ?: (listOf(command) + args)
        SecretDetector.secretLookingArgs(target.drop(1)).forEach {
            warn("argument $it looks like it carries a secret on the command line; move it to an env var to migrate it")
        }
        val candidates = candidates(server, McpEntry.env(e))
        if (candidates.isEmpty()) return null
        if (!McpEntry.hasPlainArgs(e)) {
            warn("args contains something other than strings and numbers; skipped")
            return null
        }
        commandProblem(target.first(), target.drop(1))?.let {
            warn("thurin could not launch this server ($it); skipped")
            return null
        }
        // Windows treats variable names that differ only in case as the same variable.
        val used = wrapped?.unhide.orEmpty().map { it.first.uppercase() }.toMutableSet()
        return entry(config, server, EntryKind.STDIO, candidates, warn) { name, _ ->
            EnvPolicy.variableProblem(name) ?: if (used.add(name.uppercase())) null else "the variable is set more than once"
        }
    }

    private fun candidates(server: ServerRef, values: Map<String, String>): Map<String, String> = values.filter { (k, v) ->
        SecretDetector.isSecret(k, v) && k !in excludes && "${server.name}:$k" !in excludes
    }

    private fun entry(
        config: McpConfigFile,
        server: ServerRef,
        kind: EntryKind,
        candidates: Map<String, String>,
        warn: (String) -> Unit,
        problem: (name: String, value: String) -> String?,
    ): PlannedEntry? {
        val secrets = candidates.mapNotNull { (name, value) ->
            val reason = secretSizeProblem(value)
                ?: (if (value.contains('\u0000')) "the value contains a NUL character" else null)
                ?: problem(name, value)
            if (reason == null) {
                PlannedSecret(name, value, nameGenerator(server.name))
            } else {
                warn("$name was left in place: $reason")
                null
            }
        }
        return if (secrets.isEmpty()) null else PlannedEntry(config, server, kind, secrets)
    }
}
