package com.jitunicornfx.thurin.config

import com.jitunicornfx.thurin.ConfigChangedException
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.util.FilePerms
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** Writes config files atomically and refuses to clobber concurrent edits. */
object AtomicConfigWriter {
    fun assertUnchanged(config: McpConfigFile) {
        val current = try {
            Files.readAllBytes(config.realPath)
        } catch (e: IOException) {
            throw ConfigChangedException(config.path.toString())
        }
        if (McpConfigFile.sha256(current) != config.sha256) throw ConfigChangedException(config.path.toString())
    }

    fun write(config: McpConfigFile, newRoot: JsonObject) {
        assertUnchanged(config)
        val target = config.realPath
        val tmp = Files.createTempFile(target.parent, ".${target.fileName}.", ".thurin-tmp")
        try {
            FilePerms.copyPermissions(target, tmp)
            Files.write(tmp, config.render(newRoot))
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            throw ThurinException(
                "could not write ${config.path} (${e.javaClass.simpleName}). If Claude has it open, quit Claude and retry.",
            )
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}

/**
 * Saves the original configs to `~/.thurin/backups/thurin.<timestamp>.json`. The backup contains
 * plaintext secrets, so the directory and file are owner-only and `inspect` warns while it exists.
 */
class BackupWriter(private val backupsDir: Path, private val clock: Clock) {
    fun write(configs: List<McpConfigFile>): Path {
        FilePerms.ensureOwnerOnlyDirectory(backupsDir.parent)
        FilePerms.ensureOwnerOnlyDirectory(backupsDir)
        val stamp = STAMP.format(clock.instant().atZone(ZoneId.systemDefault()))
        var file = backupsDir.resolve("thurin.$stamp.json")
        var n = 1
        while (Files.exists(file)) file = backupsDir.resolve("thurin.$stamp-${n++}.json")
        FilePerms.createOwnerOnlyFile(file)
        val content = JsonObject(
            linkedMapOf(
                "createdBy" to JsonPrimitive("thurin migrate-secrets"),
                "createdAt" to JsonPrimitive(clock.instant().toString()),
                "files" to JsonObject(configs.associate { it.path.toString() to it.root }),
            ),
        )
        Files.writeString(file, content.toString())
        return file
    }

    companion object {
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        private val FILE_PATTERN = Regex("""^thurin\.\d{8}-\d{6}(-\d+)?\.json$""")

        /** Backups in [backupsDir], oldest first. */
        fun list(backupsDir: Path): List<Path> =
            if (!backupsDir.isDirectory()) emptyList()
            else backupsDir.listDirectoryEntries().filter { it.isRegularFile() && FILE_PATTERN.matches(it.name) }.sorted()
    }
}
