package com.jitunicornfx.thurin.inspect

import com.jitunicornfx.thurin.config.BackupWriter
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.config.ServerRef
import com.jitunicornfx.thurin.migrate.McpEntry
import com.jitunicornfx.thurin.migrate.Wrapper
import com.jitunicornfx.thurin.secrets.CredentialNames
import com.jitunicornfx.thurin.secrets.SecretDetector
import com.jitunicornfx.thurin.store.CredentialStore
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

enum class Severity { ERROR, WARNING }

data class Finding(val severity: Severity, val location: String, val message: String)

/** A credential referenced by a thurin-wrapped entry. */
data class CredentialReference(val config: McpConfigFile, val server: ServerRef, val credentialName: String)

class Inspector(private val storeProvider: () -> CredentialStore, private val backupsDir: Path) {

    fun references(configs: List<McpConfigFile>): List<CredentialReference> = buildList {
        for (config in configs) for (server in config.servers()) {
            val e = server.entry
            Wrapper.parseLaunchArgs(McpEntry.args(e))
                ?.takeIf { Wrapper.isThurinCommand(McpEntry.command(e)) }
                ?.unhide?.forEach { (_, cred) -> add(CredentialReference(config, server, cred)) }
            McpEntry.headersHelper(e)?.let(Wrapper::parseHeadersHelper)?.headers?.forEach { (_, template) ->
                Wrapper.placeholders(template).forEach { add(CredentialReference(config, server, it)) }
            }
        }
    }

    fun inspect(configs: List<McpConfigFile>): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (config in configs) for (server in config.servers()) {
            findings += inspectEntry("${config.path} > ${server.label}", server)
        }

        val refs = references(configs)
        if (refs.isNotEmpty()) {
            val store = storeProvider()
            val exists = mutableMapOf<String, Boolean>()
            for (ref in refs) {
                val where = "${ref.config.path} > ${ref.server.label}"
                if (!CredentialNames.isValid(ref.credentialName)) {
                    findings += Finding(Severity.ERROR, where, "invalid credential name '${ref.credentialName.take(100)}'")
                    continue
                }
                if (!exists.getOrPut(ref.credentialName) { store.exists(ref.credentialName) }) {
                    findings += Finding(Severity.ERROR, where, "credential ${ref.credentialName} is missing from ${store.description}")
                }
            }
        }

        backupFiles().forEach {
            findings += Finding(
                Severity.WARNING, it.toString(),
                "migration backup contains plaintext secrets; delete it once the migrated servers work",
            )
        }
        return findings
    }

    fun backupFiles(): List<Path> =
        if (!backupsDir.isDirectory()) emptyList()
        else backupsDir.listDirectoryEntries().filter { Files.isRegularFile(it) && BackupWriter.FILE_PATTERN.matches(it.name) }.sorted()

    private fun inspectEntry(where: String, server: ServerRef): List<Finding> {
        val e = server.entry
        val out = mutableListOf<Finding>()
        if (McpEntry.isHttp(e)) {
            McpEntry.headers(e).filter { (k, v) -> SecretDetector.isSecret(k, v) }.keys.forEach {
                out += Finding(Severity.ERROR, where, "header '$it' holds a plaintext credential not wrapped by thurin")
            }
            McpEntry.headersHelper(e)?.let { helper ->
                val spec = Wrapper.parseHeadersHelper(helper)
                if (spec == null && Wrapper.shellSplit(helper)?.firstOrNull()?.let(Wrapper::isThurinCommand) == true) {
                    out += Finding(Severity.ERROR, where, "thurin headersHelper is malformed")
                }
                if (spec != null && !isAbsolute(spec.thurinPath)) {
                    out += Finding(Severity.WARNING, where, "headersHelper runs 'thurin' via PATH; use an absolute path")
                }
            }
            return out
        }

        val command = McpEntry.command(e) ?: return out
        val args = McpEntry.args(e)
        var target = args
        if (Wrapper.isThurinCommand(command)) {
            val spec = Wrapper.parseLaunchArgs(args)
            if (spec == null) {
                out += Finding(Severity.ERROR, where, "thurin entry is malformed (expected: launch [--unhide VAR=credential]... -- command args...)")
                return out
            }
            if (!isAbsolute(command)) {
                out += Finding(Severity.WARNING, where, "command 'thurin' is resolved through PATH; use an absolute path")
            }
            target = spec.target.drop(1)
        }
        McpEntry.env(e).filter { (k, v) -> SecretDetector.isSecret(k, v) }.keys.forEach {
            out += Finding(Severity.ERROR, where, "env '$it' holds a plaintext credential not wrapped by thurin")
        }
        SecretDetector.secretLookingArgs(target).forEach {
            out += Finding(Severity.WARNING, where, "argument $it appears to pass a secret on the command line")
        }
        return out
    }

    private fun isAbsolute(p: String) = runCatching { Path.of(p).isAbsolute }.getOrDefault(false) || p.startsWith("/")
}
