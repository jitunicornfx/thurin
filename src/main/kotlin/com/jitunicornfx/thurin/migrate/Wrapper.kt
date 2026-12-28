package com.jitunicornfx.thurin.migrate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A parsed `thurin launch` argument list. */
data class LaunchSpec(val unhide: List<Pair<String, String>>, val target: List<String>)

/** A parsed `thurin headers` helper command. */
data class HeadersSpec(val thurinPath: String, val headers: List<Pair<String, String>>)

/**
 * Pure functions that turn MCP entries into thurin-wrapped entries and parse them back.
 * Key order and unknown keys are preserved.
 */
object Wrapper {
    const val UNHIDE = "--unhide"
    private val SAFE_HEADER = Regex("^[A-Za-z0-9_-]{1,128}$")
    private val PLACEHOLDER = Regex("""\{\{([^{}]+)\}\}""")

    fun isThurinCommand(command: String?): Boolean {
        if (command.isNullOrBlank()) return false
        val base = command.substringAfterLast('/').substringAfterLast('\\').lowercase()
        return base == "thurin" || base == "thurin.exe"
    }

    fun isWrappedStdio(entry: JsonObject): Boolean =
        isThurinCommand(McpEntry.command(entry)) && McpEntry.args(entry).firstOrNull() == "launch"

    /** True for any entry thurin runs or supplies headers for. */
    fun isWrapped(entry: JsonObject): Boolean =
        isWrappedStdio(entry) || McpEntry.headersHelper(entry)?.let(::parseHeadersHelper) != null

    /** Parses `launch [--unhide VAR=cred]... -- target...`, or returns null if malformed. */
    fun parseLaunchArgs(args: List<String>): LaunchSpec? {
        if (args.firstOrNull() != "launch") return null
        val unhide = mutableListOf<Pair<String, String>>()
        var i = 1
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--" -> {
                    val target = args.drop(i + 1)
                    return if (target.isEmpty()) null else LaunchSpec(unhide, target)
                }
                a == UNHIDE -> {
                    val pair = args.getOrNull(i + 1)?.let(::splitPair) ?: return null
                    unhide += pair
                    i += 2
                }
                a.startsWith("$UNHIDE=") -> {
                    unhide += splitPair(a.removePrefix("$UNHIDE=")) ?: return null
                    i += 1
                }
                else -> return null
            }
        }
        return null // no "--"
    }

    fun splitPair(s: String): Pair<String, String>? {
        val idx = s.indexOf('=')
        if (idx <= 0 || idx == s.length - 1) return null
        return s.substring(0, idx) to s.substring(idx + 1)
    }

    fun placeholders(template: String): List<String> = PLACEHOLDER.findAll(template).map { it.groupValues[1] }.toList()

    fun placeholder(credentialName: String) = "{{$credentialName}}"

    /**
     * Wraps a stdio entry: [moved] maps env var -> credential name. Moved vars leave `env`;
     * an already-wrapped entry just gains extra `--unhide` pairs.
     */
    fun wrapStdio(entry: JsonObject, thurinPath: String, moved: Map<String, String>): JsonObject {
        val unhideArgs = moved.flatMap { (variable, cred) -> listOf(UNHIDE, "$variable=$cred") }
        val newArgs: List<String>
        val newCommand: String
        if (isWrappedStdio(entry)) {
            val args = McpEntry.args(entry)
            val sep = args.indexOf("--")
            require(sep > 0) { "malformed thurin entry" }
            newArgs = args.subList(0, sep) + unhideArgs + args.subList(sep, args.size)
            newCommand = McpEntry.command(entry)!!
        } else {
            val command = requireNotNull(McpEntry.command(entry)) { "stdio entry has no command" }
            newArgs = listOf("launch") + unhideArgs + "--" + command + McpEntry.args(entry)
            newCommand = thurinPath
        }
        val out = LinkedHashMap<String, JsonElement>(entry)
        out["command"] = JsonPrimitive(newCommand)
        out["args"] = JsonArray(newArgs.map(::JsonPrimitive))
        removeKeys(out, "env", moved.keys)
        return JsonObject(out)
    }

    /**
     * Wraps an http entry: [moved] maps header name -> credential name. Moved headers leave
     * `headers` and are produced at connect time by a `headersHelper` that runs `thurin headers`.
     */
    fun wrapHttp(entry: JsonObject, thurinPath: String, moved: Map<String, String>): JsonObject {
        val existing = McpEntry.headersHelper(entry)?.let(::parseHeadersHelper)
        val helperPath = existing?.thurinPath ?: thurinPath
        val headers = (existing?.headers ?: emptyList()) + moved.map { (h, cred) -> h to placeholder(cred) }
        val out = LinkedHashMap<String, JsonElement>(entry)
        removeKeys(out, "headers", moved.keys)
        out["headersHelper"] = JsonPrimitive(headersHelperCommand(helperPath, headers))
        return JsonObject(out)
    }

    /**
     * Builds the `headersHelper` shell command. Claude Code runs it through a shell, so the path
     * uses forward slashes (valid for both cmd.exe and POSIX shells) and every token is double-quoted.
     * Anything a shell would still interpret inside double quotes is refused.
     */
    fun headersHelperCommand(thurinPath: String, headers: List<Pair<String, String>>): String {
        val path = thurinPath.replace('\\', '/')
        require(canRender(HeadersSpec(path, headers))) { "unsafe character in the headersHelper command" }
        return buildString {
            append('"').append(path).append('"').append(" headers")
            headers.forEach { (name, template) -> append(" --header \"").append(name).append('=').append(template).append('"') }
        }
    }

    /** True when [spec] can be written as a shell command without anything being expanded. */
    fun canRender(spec: HeadersSpec): Boolean =
        isQuotable(spec.thurinPath.replace('\\', '/')) && spec.headers.all { (name, template) -> isSafeHeaderName(name) && isQuotable(template) }

    fun isSafeHeaderName(name: String): Boolean = SAFE_HEADER.matches(name)

    /** No character that cmd.exe or a POSIX shell treats specially inside double quotes. */
    fun isQuotable(text: String): Boolean = text.none { it in "\"$`\\%!" || it.isISOControl() }

    /** Parses a helper produced by [headersHelperCommand]; null if it isn't a thurin helper. */
    fun parseHeadersHelper(command: String): HeadersSpec? {
        val tokens = shellSplit(command) ?: return null
        if (tokens.size < 2 || !isThurinCommand(tokens[0]) || tokens[1] != "headers") return null
        val headers = mutableListOf<Pair<String, String>>()
        var i = 2
        while (i < tokens.size) {
            val t = tokens[i]
            val value = when {
                t == "--header" -> tokens.getOrNull(i + 1).also { i += 2 }
                t.startsWith("--header=") -> t.removePrefix("--header=").also { i += 1 }
                else -> return null
            } ?: return null
            headers += splitPair(value) ?: return null
        }
        return HeadersSpec(tokens[0], headers)
    }

    /** Minimal quote-aware splitter: handles '...' and "..." groups; backslashes are literal. */
    fun shellSplit(s: String): List<String>? {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var inToken = false
        for (c in s) {
            when {
                quote != null -> if (c == quote) quote = null else cur.append(c)
                c == '"' || c == '\'' -> { quote = c; inToken = true }
                c.isWhitespace() -> if (inToken) { out += cur.toString(); cur.clear(); inToken = false }
                else -> { cur.append(c); inToken = true }
            }
        }
        if (quote != null) return null
        if (inToken) out += cur.toString()
        return out
    }

    private fun removeKeys(entry: LinkedHashMap<String, JsonElement>, key: String, names: Set<String>) {
        val obj = entry[key] as? JsonObject ?: return
        val remaining = LinkedHashMap(obj).apply { names.forEach { remove(it) } }
        if (remaining.isEmpty()) entry.remove(key) else entry[key] = JsonObject(remaining)
    }
}
