package com.jitunicornfx.thurin.migrate

import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.AtomicConfigWriter
import com.jitunicornfx.thurin.config.ConfigKind
import com.jitunicornfx.thurin.config.ConfigTarget
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.config.ServerRef
import com.jitunicornfx.thurin.config.replaceServer
import com.jitunicornfx.thurin.config.serversIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** One config with the thurin-wrapped [servers] (from the backup) that would replace the current ones. */
class PlannedRestore(val config: McpConfigFile, val servers: List<ServerRef>)

class RestorePlan(val restores: List<PlannedRestore>, val warnings: List<String>)

/**
 * Undoes a migration from its backup. Only server entries that thurin wraps now are put back:
 * the rest of the config, which Claude has probably changed since, is left alone.
 */
object BackupRestorer {
    fun plan(backup: Path): RestorePlan {
        val files = readBackup(backup)
        val warnings = mutableListOf<String>()
        val restores = files.mapNotNull { (name, root) ->
            val path = try {
                Path.of(name)
            } catch (_: InvalidPathException) {
                throw ThurinException("$backup is not a thurin backup")
            }
            if (root !is JsonObject || !path.isAbsolute) throw ThurinException("$backup is not a thurin backup")
            if (!path.isRegularFile()) {
                warnings += "$path no longer exists; skipped"
                return@mapNotNull null
            }
            // The kind only decides whether project scopes are read; Desktop configs have none.
            val config = McpConfigFile.load(ConfigTarget(path, ConfigKind.CLAUDE_CODE))
            val originals = serversIn(root, includeProjects = true).associateBy { it.scope to it.name }
            val servers = config.servers().filter { Wrapper.isWrapped(it.entry) }.mapNotNull { current ->
                originals[current.scope to current.name]?.takeIf { it.entry != current.entry }
            }
            if (servers.isEmpty()) null else PlannedRestore(config, servers)
        }
        return RestorePlan(restores, warnings)
    }

    fun apply(plan: RestorePlan, onWritten: (Path) -> Unit) {
        plan.restores.forEach { AtomicConfigWriter.assertUnchanged(it.config) }
        for (restore in plan.restores) {
            val root = restore.servers.fold(restore.config.root) { root, server -> replaceServer(root, server, server.entry) }
            AtomicConfigWriter.write(restore.config, root)
            onWritten(restore.config.path)
        }
    }

    private fun readBackup(backup: Path): JsonObject {
        if (!backup.isRegularFile()) throw ThurinException("backup not found: $backup")
        // Don't echo the parser message: it can quote the backup, which holds plaintext secrets.
        val root = runCatching { Json.parseToJsonElement(Files.readString(backup)) as? JsonObject }.getOrNull()
        return root?.get("files") as? JsonObject ?: throw ThurinException("$backup is not a thurin backup")
    }
}
