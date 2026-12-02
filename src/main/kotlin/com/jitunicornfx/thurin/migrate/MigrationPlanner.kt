package com.jitunicornfx.thurin.migrate

import com.jitunicornfx.thurin.config.ConfigKind
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.config.ServerRef
import com.jitunicornfx.thurin.secrets.CredentialNames
import com.jitunicornfx.thurin.secrets.SecretDetector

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
 * the user chose to keep in place.
 */
class MigrationPlanner(
    private val excludes: Set<String> = emptySet(),
    private val nameGenerator: (String) -> String = CredentialNames::generate,
) {
    fun plan(configs: List<McpConfigFile>): MigrationPlan {
        val entries = mutableListOf<PlannedEntry>()
        val warnings = mutableListOf<String>()
        for (config in configs) {
            for (server in config.servers()) {
                val where = "${config.path} > ${server.label}"
                val e = server.entry
                if (McpEntry.isHttp(e)) {
                    val secrets = McpEntry.headers(e).filter { (k, v) -> SecretDetector.isSecret(k, v) && !excluded(server, k) }
                    if (secrets.isEmpty()) continue
                    if (config.kind == ConfigKind.CLAUDE_DESKTOP) {
                        warnings += "$where: http headers can only be wrapped in Claude Code's .claude.json (headersHelper); skipped"
                        continue
                    }
                    val helper = McpEntry.headersHelper(e)
                    if (helper != null && Wrapper.parseHeadersHelper(helper) == null) {
                        warnings += "$where: already has a non-thurin headersHelper; skipped"
                        continue
                    }
                    entries += PlannedEntry(config, server, EntryKind.HTTP, secrets.map { (k, v) -> PlannedSecret(k, v, nameGenerator(server.name)) })
                } else {
                    val command = McpEntry.command(e) ?: continue
                    val args = McpEntry.args(e)
                    if (Wrapper.isThurinCommand(command) && Wrapper.parseLaunchArgs(args) == null) {
                        warnings += "$where: thurin entry is malformed; skipped"
                        continue
                    }
                    val target = if (Wrapper.isWrappedStdio(e)) Wrapper.parseLaunchArgs(args)!!.target.drop(1) else args
                    SecretDetector.secretLookingArgs(target).forEach {
                        warnings += "$where: argument $it looks like it carries a secret on the command line; move it to an env var to migrate it"
                    }
                    val secrets = McpEntry.env(e).filter { (k, v) -> SecretDetector.isSecret(k, v) && !excluded(server, k) }
                    if (secrets.isEmpty()) continue
                    entries += PlannedEntry(config, server, EntryKind.STDIO, secrets.map { (k, v) -> PlannedSecret(k, v, nameGenerator(server.name)) })
                }
            }
        }
        return MigrationPlan(configs, entries, warnings)
    }

    private fun excluded(server: ServerRef, key: String) = key in excludes || "${server.name}:$key" in excludes
}
