package com.jitunicornfx.thurin.migrate

import com.jitunicornfx.thurin.ConfigChangedException
import com.jitunicornfx.thurin.FakeConsole
import com.jitunicornfx.thurin.INSIGHTIDR_CONFIG
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.config.BackupWriter
import com.jitunicornfx.thurin.config.ConfigKind
import com.jitunicornfx.thurin.config.ConfigTarget
import com.jitunicornfx.thurin.config.McpConfigFile
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.util.FilePerms
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

class MigrationSpec : FunSpec({
    val clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC)

    fun setup(text: String = INSIGHTIDR_CONFIG): Triple<java.nio.file.Path, McpConfigFile, java.nio.file.Path> {
        val dir = newTempDir()
        val file = dir.resolve(".claude.json").also { it.writeText(text) }
        return Triple(file, McpConfigFile.load(ConfigTarget(file, ConfigKind.CLAUDE_CODE)), dir.resolve(".thurin/backups"))
    }

    var counter = 0
    val planner = MigrationPlanner(nameGenerator = { "$it-00000000-0000-4000-8000-00000000000${counter++ % 10}" })

    beforeEach { counter = 0 }

    test("plan finds stdio env secrets and project http headers only") {
        val (_, config, _) = setup()
        val plan = planner.plan(listOf(config))
        plan.entries.map { it.server.name to it.secrets.map(PlannedSecret::key) } shouldBe listOf(
            "insightidr" to listOf("INSIGHTIDR_API_KEY"),
            "remote" to listOf("Authorization"),
        )
        plan.entries[1].server.project shouldBe "/work/app"
        plan.toString() shouldNotContain "fake-text-here"
    }

    test("excludes keep a variable in place") {
        val (_, config, _) = setup()
        MigrationPlanner(setOf("insightidr:INSIGHTIDR_API_KEY", "Authorization")).plan(listOf(config)).isEmpty shouldBe true
    }

    test("http secrets in Claude Desktop config are skipped with a warning") {
        val dir = newTempDir()
        val file = dir.resolve("claude_desktop_config.json").also { it.writeText(INSIGHTIDR_CONFIG) }
        val plan = planner.plan(listOf(McpConfigFile.load(ConfigTarget(file, ConfigKind.CLAUDE_DESKTOP))))
        plan.entries.map { it.server.name } shouldBe listOf("insightidr") // projects are a Claude Code concept
    }

    test("execute stores, backs up and rewrites") {
        val (file, config, backups) = setup()
        val store = InMemoryCredentialStore()
        val log = mutableListOf<String>()
        val result = MigrationExecutor(store, FakeConsole(confirmAnswer = true), BackupWriter(backups, clock), "/opt/thurin/thurin") { log += it }
            .execute(planner.plan(listOf(config)), assumeYes = false)

        result.shouldBeInstanceOf<MigrationResult.Completed>()
        store.items.values.toSet() shouldBe setOf("fake-text-here-for-placeholder", "Bearer abc123")
        val text = file.readText()
        text shouldNotContain "fake-text-here-for-placeholder"
        text shouldNotContain "abc123"
        text shouldContain "\"command\": \"/opt/thurin/thurin\""
        text shouldContain "INSIGHTIDR_API_KEY=insightidr-00000000-0000-4000-8000-000000000000"
        text shouldContain "\"numStartups\": 5"
        text shouldContain "headersHelper"
        log.joinToString() shouldNotContain "fake-text"

        val backup = result.backup
        backup.fileName.toString() shouldBe "thurin.${java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(clock.instant().atZone(java.time.ZoneId.systemDefault()))}.json"
        backup.readText() shouldContain "fake-text-here-for-placeholder"
        FilePerms.isOwnerOnly(backup) shouldBe true

        // Second run finds nothing left to do.
        planner.plan(listOf(McpConfigFile.load(ConfigTarget(file, ConfigKind.CLAUDE_CODE)))).isEmpty shouldBe true
    }

    test("declining rolls the credentials back and leaves the file alone") {
        val (file, config, backups) = setup()
        val store = InMemoryCredentialStore()
        val result = MigrationExecutor(store, FakeConsole(confirmAnswer = false), BackupWriter(backups, clock), "/t") {}
            .execute(planner.plan(listOf(config)), assumeYes = false)
        result shouldBe MigrationResult.Declined
        store.items.shouldBeEmpty()
        file.readText() shouldBe INSIGHTIDR_CONFIG
        Files.exists(backups) shouldBe false
    }

    test("a store failure part-way rolls back and changes nothing") {
        val (file, config, backups) = setup()
        val store = InMemoryCredentialStore(failOnPut = 2)
        shouldThrow<ThurinException> {
            MigrationExecutor(store, FakeConsole(), BackupWriter(backups, clock), "/t") {}.execute(planner.plan(listOf(config)), assumeYes = true)
        }
        store.items.shouldBeEmpty()
        file.readText() shouldBe INSIGHTIDR_CONFIG
    }

    test("a config edited concurrently aborts before writing") {
        val (file, config, backups) = setup()
        val store = InMemoryCredentialStore()
        val plan = planner.plan(listOf(config))
        file.writeText(INSIGHTIDR_CONFIG.replace("\"numStartups\": 5", "\"numStartups\": 6"))
        shouldThrow<ConfigChangedException> {
            MigrationExecutor(store, FakeConsole(), BackupWriter(backups, clock), "/t") {}.execute(plan, assumeYes = true)
        }
        store.items.shouldBeEmpty()
        file.readText() shouldContain "\"numStartups\": 6"
    }

    test("CRLF line endings and BOM are preserved") {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val dir = newTempDir()
        val file = dir.resolve("c.json")
        Files.write(file, bom + INSIGHTIDR_CONFIG.replace("\n", "\r\n").toByteArray())
        val config = McpConfigFile.load(ConfigTarget(file, ConfigKind.CLAUDE_DESKTOP))
        MigrationExecutor(InMemoryCredentialStore(), FakeConsole(), BackupWriter(dir.resolve("b"), clock), "/t") {}
            .execute(planner.plan(listOf(config)), assumeYes = true)
        val bytes = Files.readAllBytes(file)
        bytes.take(3) shouldBe bom.toList()
        String(bytes, Charsets.UTF_8).replace("\r\n", "") shouldNotContain "\n"
        dir.resolve("b").listDirectoryEntries() shouldHaveSize 1
    }
})
