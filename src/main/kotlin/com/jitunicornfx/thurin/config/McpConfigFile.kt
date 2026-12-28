package com.jitunicornfx.thurin.config

import com.jitunicornfx.thurin.ThurinException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** One MCP server entry inside a config file. */
data class ServerRef(
    /** Keys leading to the `mcpServers` object, e.g. `[mcpServers]` or `[projects, /path, mcpServers]`. */
    val scope: List<String>,
    val name: String,
    val entry: JsonObject,
) {
    /** Project path for project-scoped servers in `.claude.json`. */
    val project: String? get() = if (scope.size == 3) scope[1] else null

    val label: String get() = project?.let { "$name (project $it)" } ?: name

    /** Never include [entry]: it can hold plaintext secrets. */
    override fun toString() = "ServerRef(scope=$scope, name=$name)"
}

/** A parsed config file plus what is needed to write it back safely. */
class McpConfigFile private constructor(
    val target: ConfigTarget,
    /** The file actually written (symlinks resolved). */
    val realPath: Path,
    val originalText: String,
    val hadBom: Boolean,
    val sha256: String,
    val root: JsonObject,
) {
    val path: Path get() = target.path
    val kind: ConfigKind get() = target.kind

    fun servers(): List<ServerRef> = serversIn(root, includeProjects = kind == ConfigKind.CLAUDE_CODE)

    /** Serializes [newRoot] in the same style (2-space indent, line endings, BOM) as the original. */
    fun render(newRoot: JsonObject): ByteArray {
        var text = PRETTY.encodeToString(JsonElement.serializer(), newRoot)
        val newline = if (originalText.contains("\r\n")) "\r\n" else "\n"
        if (newline != "\n") text = text.replace("\n", newline)
        if (originalText.endsWith("\n")) text += newline
        val body = text.toByteArray(Charsets.UTF_8)
        return if (hadBom) BOM + body else body
    }

    companion object {
        private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        @OptIn(ExperimentalSerializationApi::class)
        private val PRETTY = Json {
            prettyPrint = true
            prettyPrintIndent = "  "
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun load(target: ConfigTarget): McpConfigFile {
            val (real, bytes) = try {
                target.path.toRealPath().let { it to Files.readAllBytes(it) }
            } catch (e: IOException) {
                throw ThurinException("cannot read ${target.path} (${e.javaClass.simpleName})")
            }
            val hadBom = bytes.size >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]
            val text = String(bytes, if (hadBom) 3 else 0, bytes.size - if (hadBom) 3 else 0, Charsets.UTF_8)
            val root = try {
                if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text) as? JsonObject
            } catch (e: Exception) {
                // Don't echo the parser message: it can quote file content, which may include secrets.
                throw ThurinException("${target.path} is not valid JSON")
            } ?: throw ThurinException("${target.path} does not contain a JSON object")
            return McpConfigFile(target, real, text, hadBom, sha256(bytes), root)
        }
    }
}

/** The MCP servers in a config: top level and, for `.claude.json`, per project. */
fun serversIn(root: JsonObject, includeProjects: Boolean): List<ServerRef> = buildList {
    (root["mcpServers"] as? JsonObject)?.forEach { (name, entry) ->
        if (entry is JsonObject) add(ServerRef(listOf("mcpServers"), name, entry))
    }
    if (includeProjects) {
        (root["projects"] as? JsonObject)?.forEach { (project, value) ->
            ((value as? JsonObject)?.get("mcpServers") as? JsonObject)?.forEach { (name, entry) ->
                if (entry is JsonObject) add(ServerRef(listOf("projects", project, "mcpServers"), name, entry))
            }
        }
    }
}

/** Returns a copy of this object with the object at [path] replaced by [transform]'s result. */
fun JsonObject.updatedAt(path: List<String>, transform: (JsonObject) -> JsonObject): JsonObject {
    if (path.isEmpty()) return transform(this)
    val child = this[path.first()] as? JsonObject
        ?: throw IllegalStateException("missing JSON object at '${path.first()}'")
    return JsonObject(LinkedHashMap(this).apply { put(path.first(), child.updatedAt(path.drop(1), transform)) })
}

/** Replaces one server entry inside [root]. */
fun replaceServer(root: JsonObject, server: ServerRef, newEntry: JsonObject): JsonObject =
    root.updatedAt(server.scope) { servers -> JsonObject(LinkedHashMap(servers).apply { put(server.name, newEntry) }) }
