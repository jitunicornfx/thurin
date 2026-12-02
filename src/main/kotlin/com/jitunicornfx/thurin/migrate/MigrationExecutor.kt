package com.jitunicornfx.thurin.migrate

import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.AtomicConfigWriter
import com.jitunicornfx.thurin.config.BackupWriter
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.config.replaceServer
import com.jitunicornfx.thurin.store.CredentialStore
import com.jitunicornfx.thurin.util.Console
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

sealed interface MigrationResult {
    data class Completed(val backup: Path, val written: List<Path>) : MigrationResult
    data object Declined : MigrationResult
}

/**
 * Applies a [MigrationPlan]:
 * 1. store every secret and read it back;
 * 2. ask before touching any config (unless [assumeYes]);
 * 3. write the owner-only backup;
 * 4. rewrite each config atomically.
 * Credentials created in this run are deleted again if the user declines, or if anything fails
 * before the first config is written.
 */
class MigrationExecutor(
    private val store: CredentialStore,
    private val console: Console,
    private val backupWriter: BackupWriter,
    private val thurinPath: String,
    private val log: (String) -> Unit,
) {
    fun execute(plan: MigrationPlan, assumeYes: Boolean): MigrationResult {
        val created = mutableListOf<String>()
        val written = mutableListOf<Path>()
        var backup: Path? = null
        try {
            for (entry in plan.entries) {
                for (secret in entry.secrets) {
                    store.put(secret.credentialName, secret.value)
                    created += secret.credentialName
                    if (store.get(secret.credentialName) != secret.value) {
                        throw ThurinException("verification failed for ${secret.credentialName}: the stored value does not match")
                    }
                }
            }
            log("Stored and verified ${created.size} credential(s) in ${store.description}.")

            val touched = plan.entries.map { it.config }.distinct()
            val noun = if (plan.entries.size == 1) "entry" else "entries"
            if (!assumeYes && !console.confirm("Replace ${plan.entries.size} MCP $noun in ${touched.size} file(s) with the thurin wrapper?")) {
                rollback(created)
                log("Nothing was replaced; the credentials stored in this run were removed again.")
                return MigrationResult.Declined
            }

            val newRoots = touched.associateWith { config -> rewrite(config, plan.entries.filter { it.config === config }) }
            touched.forEach(AtomicConfigWriter::assertUnchanged)
            backup = backupWriter.write(touched)
            log("Backup of the original configs (contains plaintext secrets): $backup")

            for ((config, root) in newRoots) {
                AtomicConfigWriter.write(config, root)
                written.add(config.path)
            }
            return MigrationResult.Completed(backup, written)
        } catch (e: Exception) {
            if (written.isEmpty()) {
                if (created.isNotEmpty()) {
                    rollback(created)
                    log("Rolled back ${created.size} credential(s) created in this run; no config was changed.")
                }
            } else {
                // Some configs already point at the new credentials, so they must stay.
                log("Stopped after writing ${written.size} file(s). Credentials were kept; the originals are in $backup.")
            }
            throw e
        }
    }

    private fun rewrite(config: McpConfigFile, entries: List<PlannedEntry>): JsonObject =
        entries.fold(config.root) { root, planned ->
            val moved = planned.secrets.associate { it.key to it.credentialName }
            val newEntry = when (planned.kind) {
                EntryKind.STDIO -> Wrapper.wrapStdio(planned.server.entry, thurinPath, moved)
                EntryKind.HTTP -> Wrapper.wrapHttp(planned.server.entry, thurinPath, moved)
            }
            replaceServer(root, planned.server, newEntry)
        }

    private fun rollback(names: List<String>) {
        names.forEach { runCatching { store.delete(it) } }
    }
}
