package com.jitunicornfx.thurin.migrate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Read helpers for an `mcpServers` entry; unknown keys are left alone. */
object McpEntry {
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    fun type(entry: JsonObject): String? = entry["type"].str()

    fun isHttp(entry: JsonObject): Boolean {
        val type = type(entry)
        return type == "http" || type == "sse" || (entry["command"] == null && entry["url"] != null)
    }

    fun command(entry: JsonObject): String? = entry["command"].str()

    fun url(entry: JsonObject): String? = entry["url"].str()

    /** Arguments as text: an unquoted number or boolean becomes what the server would receive. */
    fun args(entry: JsonObject): List<String> =
        (entry["args"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    /** False when [args] would lose something, such as a null or a nested list. */
    fun hasPlainArgs(entry: JsonObject): Boolean {
        val args = entry["args"] ?: return true
        return args is JsonArray && args.all { it is JsonPrimitive && it !is JsonNull }
    }

    /** String-valued members of [key] (`env` or `headers`), in file order. */
    fun stringMap(entry: JsonObject, key: String): Map<String, String> =
        (entry[key] as? JsonObject)?.entries?.mapNotNull { (k, v) -> v.str()?.let { k to it } }?.toMap(LinkedHashMap())
            ?: emptyMap()

    fun env(entry: JsonObject) = stringMap(entry, "env")

    fun headers(entry: JsonObject) = stringMap(entry, "headers")

    fun headersHelper(entry: JsonObject): String? = entry["headersHelper"].str()
}
