package com.jitunicornfx.thurin.inspect

import com.jitunicornfx.thurin.INSIGHTIDR_CONFIG
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.config.ConfigKind
import com.jitunicornfx.thurin.config.ConfigTarget
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.newTempDir
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class InspectorSpec : FunSpec({
    val good = "app-123e4567-e89b-42d3-a456-426614174000"
    val missing = "gone-123e4567-e89b-42d3-a456-426614174000"

    fun load(text: String): McpConfigFile {
        val f = newTempDir().resolve(".claude.json").also { it.writeText(text) }
        return McpConfigFile.load(ConfigTarget(f, ConfigKind.CLAUDE_CODE))
    }

    test("reports unwrapped secrets in env and headers") {
        val findings = Inspector({ InMemoryCredentialStore() }, newTempDir().resolve("none")).inspect(listOf(load(INSIGHTIDR_CONFIG)))
        findings.map { it.severity to it.message.substringBefore(" holds") } shouldBe listOf(
            Severity.ERROR to "env 'INSIGHTIDR_API_KEY'",
            Severity.ERROR to "header 'Authorization'",
        )
    }

    test("reports missing credentials, malformed wrappers, bare thurin and secret args") {
        val store = InMemoryCredentialStore().apply { put(good, "s") }
        val config = load(
            """
            {"mcpServers": {
              "ok":   {"command": "/opt/thurin", "args": ["launch", "--unhide", "A_TOKEN=$good", "--", "node", "x.js"]},
              "miss": {"command": "/opt/thurin", "args": ["launch", "--unhide", "A_TOKEN=$missing", "--", "node"]},
              "bad":  {"command": "thurin", "args": ["launch", "node"]},
              "bare": {"command": "thurin", "args": ["launch", "--", "node", "--api-key", "abc"]},
              "web":  {"type": "http", "url": "https://x", "headersHelper": "\"/opt/thurin\" headers --header \"Authorization={{$missing}}\""}
            }}
            """,
        )
        val findings = Inspector({ store }, newTempDir()).inspect(listOf(config))
        // Entry checks come first (in file order), then the credential lookups.
        findings.map { it.location.substringAfter("> ") to it.severity } shouldBe listOf(
            "bad" to Severity.ERROR, // malformed launch args
            "bare" to Severity.WARNING, // 'thurin' resolved through PATH
            "bare" to Severity.WARNING, // --api-key on the command line
            "miss" to Severity.ERROR, // credential missing
            "web" to Severity.ERROR, // headersHelper credential missing
        )
    }

    test("a clean config with every credential present has no findings, and never touches the store without references") {
        val store = InMemoryCredentialStore().apply { put(good, "s") }
        val config = load("""{"mcpServers": {"ok": {"command": "/opt/thurin", "args": ["launch", "--unhide", "T=$good", "--", "node"]}}}""")
        Inspector({ store }, newTempDir()).inspect(listOf(config)).shouldBeEmpty()

        var opened = false
        Inspector({ opened = true; store }, newTempDir()).inspect(listOf(load("""{"mcpServers": {}}""")))
        opened shouldBe false
    }

    test("warns about leftover backups") {
        val backups = newTempDir().resolve("backups").createDirectories()
        backups.resolve("thurin.20261201-120000.json").writeText("{}")
        backups.resolve("unrelated.json").writeText("{}")
        val findings = Inspector({ InMemoryCredentialStore() }, backups).inspect(emptyList())
        findings.map { it.severity } shouldBe listOf(Severity.WARNING)
        findings.single().location.endsWith("thurin.20261201-120000.json") shouldBe true
    }
})
