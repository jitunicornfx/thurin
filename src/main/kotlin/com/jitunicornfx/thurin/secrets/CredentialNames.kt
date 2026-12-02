package com.jitunicornfx.thurin.secrets

import com.jitunicornfx.thurin.ThurinException
import java.util.UUID

/** Credential names are `<mcp-name>-<uuid4>`, restricted to a shell- and JSON-safe alphabet. */
object CredentialNames {
    private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    private const val PREFIX_MAX = 64
    val PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,${PREFIX_MAX - 1}}-$UUID_PATTERN$")

    fun isValid(name: String): Boolean = PATTERN.matches(name)

    fun requireValid(name: String): String {
        if (!isValid(name)) {
            throw ThurinException("'${name.take(100)}' is not a valid thurin credential name (expected <mcp-name>-<uuid>)")
        }
        return name
    }

    /** Turns an MCP server name into a safe prefix: invalid characters become '-'. */
    fun sanitizePrefix(mcpName: String): String {
        val cleaned = mcpName.map { if (it.isLetterOrDigit() && it.code < 128 || it == '.' || it == '_' || it == '-') it else '-' }
            .joinToString("")
            .replace(Regex("-{2,}"), "-")
            .trimStart('-', '.', '_')
            .take(PREFIX_MAX)
            .trimEnd('-')
        return cleaned.ifEmpty { "mcp" }
    }

    fun generate(mcpName: String): String = "${sanitizePrefix(mcpName)}-${UUID.randomUUID()}"
}
