package com.jitunicornfx.thurin.migrate

import com.github.ajalt.clikt.testing.CliktCommandTestResult
import com.github.ajalt.clikt.testing.test
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.cli.thurinCli
import com.jitunicornfx.thurin.isolatedEnv
import com.jitunicornfx.thurin.launch.ChildProcessRunner
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.store.CredentialStore
import com.jitunicornfx.thurin.testContext
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** A migration must never turn a server that works into one that `launch` or `headers` refuses. */
class MigrationSafetySpec : FunSpec({
    val windows = Os.current() == Os.WINDOWS

    /** A home with one config, and a fake `npx` on PATH that succeeds. */
    class Fixture(entry: String) {
        val home = newTempDir()
        val config = home.resolve(".claude.json").also { it.writeText("""{"mcpServers":{"s":$entry}}""") }
        val store = InMemoryCredentialStore()
        private val before = config.readText()
        private val self = home.resolve("thurin").also { it.writeText("") }
        private val bin = home.resolve("bin").createDirectories().also { dir ->
            dir.resolve("npx.cmd").writeText("@exit /b 0\r\n")
            dir.resolve("npx").also { it.writeText("#!/bin/sh\nexit 0\n") }.toFile().setExecutable(true)
        }
        private val context = testContext(
            home = home, store = store, self = self,
            env = isolatedEnv(home).filterKeys { !it.equals("PATH", ignoreCase = true) } + ("PATH" to bin.toString()),
            childRunner = ChildProcessRunner(),
        )
        val unchanged get() = config.readText() == before

        fun run(vararg args: String): CliktCommandTestResult = thurinCli(context).test(args.toList())
        fun migrate() = run("migrate-secrets", "--yes")
        fun entry(): JsonObject = Json.parseToJsonElement(config.readText()).jsonObject["mcpServers"]!!.jsonObject["s"]!!.jsonObject
        fun launch() = run(*McpEntry.args(entry()).toTypedArray())
    }

    fun shouldMigrateAndLaunch(entry: String): Fixture = Fixture(entry).also { f ->
        withClue(f.migrate().stderr) { f.store.items.size shouldBe 1 }
        val r = f.launch()
        withClue(r.stderr) { r.statusCode shouldBe 0 }
    }

    fun shouldBeLeftAlone(entry: String, reason: String): Fixture = Fixture(entry).also { f ->
        val r = f.migrate()
        r.statusCode shouldBe 0
        r.stderr shouldContain reason
        f.store.items.values.shouldBeEmpty()
        f.unchanged shouldBe true
    }

    test("LaunchDarkly's LD_ variables are credentials, not loader settings") {
        shouldMigrateAndLaunch("""{"command":"npx","args":["x"],"env":{"LD_ACCESS_TOKEN":"v"}}""")
    }

    test("variable names with dashes work") {
        shouldMigrateAndLaunch("""{"command":"npx","args":["x"],"env":{"my-api-key":"v"}}""")
    }

    test("variable names launch can't set are left alone") {
        shouldBeLeftAlone("""{"command":"npx","args":["x"],"env":{"api key!":"v"}}""", "not a valid environment variable name")
    }

    test("URLs with & in the arguments work") {
        shouldMigrateAndLaunch("""{"command":"npx","args":["mcp-remote","https://h/?a=1&b=2"],"env":{"API_KEY":"v"}}""")
    }

    test("arguments cmd.exe would expand are left alone").config(enabled = windows) {
        shouldBeLeftAlone("""{"command":"npx","args":["https://h/?q=a%20b"],"env":{"API_KEY":"v"}}""", "metacharacter")
        shouldBeLeftAlone("""{"command":"not-installed","args":["%PATH%"],"env":{"API_KEY":"v"}}""", "metacharacter")
    }

    test("headers and variables that contain a reference are left for Claude to fill in") {
        for (value in listOf("Bearer \${TOKEN}", "\${TOKEN:-none}", "user:\${PW}")) {
            val f = Fixture("""{"type":"http","url":"https://h","headers":{"Authorization":"$value"}}""")
            f.migrate().statusCode shouldBe 0
            f.unchanged shouldBe true
        }
    }

    test("numeric arguments are kept") {
        val f = shouldMigrateAndLaunch("""{"command":"npx","args":["--port",8080,"x"],"env":{"API_KEY":"v"}}""")
        McpEntry.args(f.entry()).takeLast(4) shouldContainExactly listOf("npx", "--port", "8080", "x")
    }

    test("arguments that can't be represented are left alone") {
        shouldBeLeftAlone("""{"command":"npx","args":["x",null],"env":{"API_KEY":"v"}}""", "args contains something other")
        shouldBeLeftAlone("""{"command":"npx","args":["x",["y"]],"env":{"API_KEY":"v"}}""", "args contains something other")
    }

    test("header names that aren't safe in a shell command are left alone") {
        for (name in listOf("X\\\"&calc&\\\"-Key", "X-\$KEY", "X-`id`-Key")) {
            shouldBeLeftAlone("""{"type":"http","url":"https://h","headers":{"$name":"v"}}""", "aren't safe in a shell")
        }
    }

    test("secrets that are too long or contain line breaks are left alone, and the rest still moves") {
        val long = "x".repeat(CredentialStore.MAX_SECRET_BYTES + 1)
        shouldBeLeftAlone("""{"type":"http","url":"https://h","headers":{"Authorization":"a\nb"}}""", "line break")
        val f = Fixture("""{"command":"npx","args":["x"],"env":{"BIG_KEY":"$long","API_KEY":"v"}}""")
        val r = f.migrate()
        r.stderr shouldContain "BIG_KEY was left in place"
        r.output shouldNotContain long
        f.store.items.values.toList() shouldContainExactly listOf("v")
        McpEntry.env(f.entry()).keys.toList() shouldContainExactly listOf("BIG_KEY")
    }

    test("a variable the wrapper already sets is not added twice") {
        val cred = "s-123e4567-e89b-42d3-a456-426614174000"
        shouldBeLeftAlone(
            """{"command":"/opt/thurin","args":["launch","--unhide","API_KEY=$cred","--","npx"],"env":{"API_KEY":"v"}}""",
            "set more than once",
        )
    }

    context("restore") {
        test("puts back only the wrapped entries and keeps later changes to the config") {
            val original = """{"command":"npx","args":["x"],"env":{"API_KEY":"v","REGION":"us"}}"""
            val f = Fixture(original)
            f.migrate().statusCode shouldBe 0
            val current = Json.parseToJsonElement(f.config.readText()).jsonObject
            val changed = JsonObject(current + ("numStartups" to Json.parseToJsonElement("7")))
            f.config.writeText(changed.toString())

            f.run("restore", "--dry-run").statusCode shouldBe 0
            f.config.readText() shouldBe changed.toString()

            val r = f.run("restore", "--yes")
            withClue(r.stderr) { r.statusCode shouldBe 0 }
            f.entry() shouldBe Json.parseToJsonElement(original)
            Json.parseToJsonElement(f.config.readText()).jsonObject["numStartups"].toString() shouldBe "7"
            f.store.items.size shouldBe 1
            f.run("restore", "--yes").stdout shouldContain "Nothing to restore"
        }

        test("refuses files that aren't backups, without quoting them") {
            val f = Fixture("""{"command":"npx"}""")
            f.run("restore").statusCode shouldBe 1
            for (content in listOf("s3cret {", "[]", """{"files":{"relative":{}}}""", """{"files":{"relative":"s3cret"}}""")) {
                val file = f.home.resolve("other.json").also { it.writeText(content) }
                val r = f.run("restore", "--yes", file.toString())
                r.statusCode shouldBe 1
                r.stderr shouldContain "not a thurin backup"
                r.output shouldNotContain "s3cret"
            }
        }
    }
})
