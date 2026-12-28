package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.testing.test
import com.jitunicornfx.thurin.CredentialManagerUnavailableException
import com.jitunicornfx.thurin.ExitCodes
import com.jitunicornfx.thurin.FakeConsole
import com.jitunicornfx.thurin.FakeReleaseSource
import com.jitunicornfx.thurin.INSIGHTIDR_CONFIG
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.secrets.CredentialNames
import com.jitunicornfx.thurin.testContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CliSpec : FunSpec({
    val name = "insightidr-123e4567-e89b-42d3-a456-426614174000"

    test("add prints the generated credential name and warns about argv") {
        val store = InMemoryCredentialStore()
        val r = thurinCli(testContext(store = store)).test(listOf("add", "insightidr", "test credential"))
        r.statusCode shouldBe 0
        val created = r.stdout.trim()
        CredentialNames.isValid(created) shouldBe true
        created.startsWith("insightidr-") shouldBe true
        store.items[created] shouldBe "test credential"
        r.stderr shouldContain "shell history"
    }

    test("values starting with @ are taken literally, never read from a file") {
        val file = newTempDir().resolve("argfile").also { it.writeText("from-file") }
        for (value in listOf("@$file", "@s3cret")) {
            val store = InMemoryCredentialStore()
            thurinCli(testContext(store = store)).test(listOf("add", "x", value)).statusCode shouldBe 0
            store.items.values.single() shouldBe value
        }
    }

    test("inspect warns about secrets in arguments and urls") {
        val home = newTempDir()
        home.resolve(".claude.json").writeText(
            """{"mcpServers":{"a":{"command":"npx","args":["--header","Authorization: Bearer s3cret"]},"b":{"type":"http","url":"https://h/?api_key=s3cret"}}}""",
        )
        val r = thurinCli(testContext(home = home)).test(listOf("inspect"))
        r.statusCode shouldBe 1
        r.stdout shouldContain "argument Authorization"
        r.stdout shouldContain "secret (api_key)"
        r.output shouldNotContain "s3cret"
    }

    test("add reads from --stdin or the hidden prompt") {
        val store = InMemoryCredentialStore()
        thurinCli(testContext(store = store, stdin = "from-stdin\r\n")).test(listOf("add", "x", "--stdin")).statusCode shouldBe 0
        thurinCli(testContext(store = store, console = FakeConsole(secret = "typed"))).test(listOf("add", "y")).statusCode shouldBe 0
        store.items.values.toSet() shouldBe setOf("from-stdin", "typed")
        thurinCli(testContext(console = FakeConsole(secret = null))).test(listOf("add", "z")).statusCode shouldBe 1
    }

    test("set updates an existing credential and refuses unknown names") {
        val store = InMemoryCredentialStore().apply { put(name, "old") }
        thurinCli(testContext(store = store)).test(listOf("set", name, "updated-credential")).statusCode shouldBe 0
        store.items[name] shouldBe "updated-credential"
        val other = "other-123e4567-e89b-42d3-a456-426614174000"
        thurinCli(testContext(store = store)).test(listOf("set", other, "v")).statusCode shouldBe ExitCodes.CREDENTIAL_NOT_FOUND
        thurinCli(testContext(store = store)).test(listOf("set", "not valid", "v")).statusCode shouldBe 1
    }

    test("delete asks first, and warns when a config still uses the credential") {
        val home = newTempDir()
        val cfg = home.resolve(".claude.json").also {
            it.writeText("""{"mcpServers":{"s":{"command":"/opt/thurin","args":["launch","--unhide","T=$name","--","node"]}}}""")
        }
        val store = InMemoryCredentialStore().apply { put(name, "v") }
        val no = thurinCli(testContext(home = home, store = store, console = FakeConsole(confirmAnswer = false)))
            .test(listOf("delete", name, "--claude-config", cfg.toString()))
        no.statusCode shouldBe 1
        no.stderr shouldContain "still referenced"
        store.items.size shouldBe 1

        thurinCli(testContext(home = home, store = store)).test(listOf("delete", name, "--yes", "--claude-config", cfg.toString())).statusCode shouldBe 0
        store.items.shouldBeEmpty()
        thurinCli(testContext(home = home, store = store)).test(listOf("delete", name, "--yes", "--claude-config", cfg.toString()))
            .statusCode shouldBe ExitCodes.CREDENTIAL_NOT_FOUND
    }

    test("headers prints JSON with credentials substituted") {
        val store = InMemoryCredentialStore().apply { put(name, "Bearer abc") }
        val r = thurinCli(testContext(store = store)).test(listOf("headers", "--header", "Authorization={{$name}}", "--header", "X-Static=1"))
        r.statusCode shouldBe 0
        r.stdout shouldBe "{\"Authorization\":\"Bearer abc\",\"X-Static\":\"1\"}\n"
    }

    test("headers refuses header injection and unknown credentials") {
        val store = InMemoryCredentialStore().apply { put(name, "abc\r\nX-Evil: 1") }
        thurinCli(testContext(store = store)).test(listOf("headers", "--header", "A={{$name}}")).statusCode shouldBe 1
        thurinCli(testContext(store = store)).test(listOf("headers", "--header", "Bad Name=x")).statusCode shouldBe 1
        thurinCli(testContext(store = InMemoryCredentialStore())).test(listOf("headers", "--header", "A={{$name}}"))
            .statusCode shouldBe ExitCodes.CREDENTIAL_NOT_FOUND
    }

    test("no Credential Manager means exit 3 with an explanation") {
        val ctx = testContext(stdin = "value", storeProvider = { throw CredentialManagerUnavailableException("test") })
        val r = thurinCli(ctx).test(listOf("add", "x", "--stdin"))
        r.statusCode shouldBe ExitCodes.NO_CREDENTIAL_MANAGER
        r.stderr shouldContain "No Credential Manager available"
    }

    test("migrate-secrets --dry-run reports without changing anything or printing secrets") {
        val home = newTempDir()
        val cfg = home.resolve(".claude.json").also { it.writeText(INSIGHTIDR_CONFIG) }
        val store = InMemoryCredentialStore()
        val r = thurinCli(testContext(home = home, store = store)).test(listOf("migrate-secrets", "--dry-run", "--claude-config", cfg.toString()))
        r.statusCode shouldBe 0
        r.stdout shouldContain "INSIGHTIDR_API_KEY -> insightidr-"
        r.stdout shouldNotContain "INSIGHTIDR_REGION"
        r.output shouldNotContain "fake-text-here"
        r.output shouldNotContain "abc123"
        store.items.shouldBeEmpty()
        cfg.readText() shouldBe INSIGHTIDR_CONFIG
    }

    test("migrate-secrets --yes migrates using --thurin-path, then inspect only warns about the backup") {
        val home = newTempDir()
        val cfg = home.resolve(".claude.json").also { it.writeText(INSIGHTIDR_CONFIG) }
        val fakeExe = home.resolve("thurin.exe").also { it.writeText("") }
        val store = InMemoryCredentialStore()
        val r = thurinCli(testContext(home = home, store = store))
            .test(listOf("migrate-secrets", "--yes", "--claude-config", cfg.toString(), "--desktop-config", cfg.toString(), "--thurin-path", fakeExe.toString()))
        r.statusCode shouldBe 0
        store.items.size shouldBe 2
        cfg.readText() shouldNotContain "fake-text-here"

        val inspect = thurinCli(testContext(home = home, store = store)).test(listOf("inspect", "--claude-config", cfg.toString()))
        inspect.statusCode shouldBe 1
        inspect.stdout shouldContain "migration backup contains plaintext secrets"
        inspect.stdout shouldNotContain "ERROR"
    }

    test("migrate-secrets without a native binary or --thurin-path refuses before storing") {
        val home = newTempDir()
        val cfg = home.resolve(".claude.json").also { it.writeText(INSIGHTIDR_CONFIG) }
        val store = InMemoryCredentialStore()
        val r = thurinCli(testContext(home = home, store = store)).test(listOf("migrate-secrets", "--yes", "--claude-config", cfg.toString()))
        r.statusCode shouldBe 1
        r.stderr shouldContain "--thurin-path"
        store.items.shouldBeEmpty()
    }

    test("interactive commands show a release notice on stderr; launch and headers never check") {
        val source = FakeReleaseSource("v99.0.0")
        val home = newTempDir()
        val r = thurinCli(testContext(home = home, releaseSource = source)).test(listOf("inspect", "--claude-config", home.resolve("x").also { it.writeText("{}") }.toString()))
        r.stderr shouldContain "A new thurin release is available: v99.0.0"
        r.stdout shouldNotContain "release"
        source.calls shouldBe 1

        val quiet = FakeReleaseSource("v99.0.0")
        val store = InMemoryCredentialStore().apply { put(name, "v") }
        thurinCli(testContext(home = newTempDir(), store = store, releaseSource = quiet)).test(listOf("headers", "--header", "A={{$name}}"))
        thurinCli(testContext(home = newTempDir(), releaseSource = quiet)).test(listOf("--no-update-check", "inspect"))
        thurinCli(testContext(home = newTempDir(), releaseSource = quiet, env = mapOf("THURIN_NO_UPDATE_CHECK" to "1"))).test(listOf("inspect"))
        quiet.calls shouldBe 0
    }

    test("--version prints the build version") {
        thurinCli(testContext()).test(listOf("--version")).stdout shouldContain com.jitunicornfx.thurin.BuildInfo.VERSION
    }
})
