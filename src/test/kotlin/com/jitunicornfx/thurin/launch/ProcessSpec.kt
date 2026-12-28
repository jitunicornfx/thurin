package com.jitunicornfx.thurin.launch

import com.github.ajalt.clikt.testing.test
import com.jitunicornfx.thurin.ChildMain
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.cli.thurinCli
import com.jitunicornfx.thurin.describeUnexpected
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.store.LinuxSecretServiceStore
import com.jitunicornfx.thurin.testContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ProcessSpec : FunSpec({
    val windows = Os.current() == Os.WINDOWS
    val java = Path(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java").toString()

    /** Writes an executable script: [cmd] on Windows, [sh] elsewhere. */
    fun script(cmd: String, sh: String): Path {
        val file = newTempDir().resolve(if (windows) "tool.cmd" else "tool")
        file.writeText(if (windows) "@echo off\r\n$cmd\r\n" else "#!/bin/sh\n$sh\n")
        file.toFile().setExecutable(true)
        return file
    }

    test("terminate also stops a descendant that ignores the first request") {
        val pidFile = newTempDir().resolve("pid")
        val launcher = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), ChildMain::class.java.name, "launcher", pidFile.toString())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val deadline = System.nanoTime() + 30_000_000_000
            while (!pidFile.exists() && System.nanoTime() < deadline) Thread.sleep(25)
            val stubborn = ProcessHandle.of(pidFile.readText().toLong()).get()
            stubborn.isAlive shouldBe true

            ChildProcessRunner(graceMillis = 1_000).terminate(launcher)

            launcher.isAlive shouldBe false
            stubborn.isAlive shouldBe false
        } finally {
            launcher.descendants().forEach { it.destroyForcibly() }
            launcher.destroyForcibly()
        }
    }

    test("cmd.exe takes quoted metacharacters literally").config(enabled = windows) {
        val tool = script(cmd = "echo %*", sh = "")
        val dir = newTempDir()
        val marker = dir.resolve("marker")
        val out = dir.resolve("out")
        val runner = ChildProcessRunner(configureIo = { it.redirectOutput(out.toFile()).redirectErrorStream(true) })
        for (arg in listOf("https://h/?a=1&b=2", "a&echo.>$marker", "a|b", "a<b>$marker", "a^b", "&echo.>$marker&", "a&b\\")) {
            val r = thurinCli(testContext(childRunner = runner)).test(listOf("launch", "--", tool.toString(), arg, "last"))
            r.statusCode shouldBe 0
            out.readText() shouldContain "\"$arg"
            out.readText() shouldContain "last"
            marker.exists() shouldBe false
        }
    }

    test("a command with characters no path can contain is reported as not found") {
        thurinCli(testContext()).test(listOf("launch", "--", "a\u0001<b")).statusCode shouldBe 127
    }

    test("a secret with a NUL character is refused without being printed") {
        val cred = "srv-123e4567-e89b-42d3-a456-426614174000"
        val store = InMemoryCredentialStore().apply { put(cred, "s3cr\u0000et") }
        val r = thurinCli(testContext(store = store)).test(listOf("launch", "--unhide", "T=$cred", "--", java, "-version"))
        r.statusCode shouldBe 1
        r.output shouldNotContain "s3cr"
    }

    test("Microsoft Store aliases are found, after real files").config(enabled = windows) {
        val aliases = Path(System.getenv("LOCALAPPDATA").orEmpty(), "Microsoft", "WindowsApps")
        val alias = runCatching { aliases.listDirectoryEntries("*.exe") }.getOrDefault(emptyList()).firstOrNull {
            !Files.isRegularFile(it) && Files.readAttributes(it, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isOther
        }
        if (alias != null) { // CI images may have none
            val command = alias.name.removeSuffix(".exe")
            CommandResolver(mapOf("PATH" to "$aliases"), windows = true, cwd = aliases).resolveOrNull(command) shouldBe alias
            val bin = newTempDir()
            val real = bin.resolve("$command.exe").also { it.writeText("") }
            CommandResolver(mapOf("PATH" to "$aliases;$bin"), windows = true, cwd = bin).resolveOrNull(command) shouldBe real
        }
    }

    test("a secret-tool that hangs is stopped") {
        val tool = script(cmd = "ping -n 20 127.0.0.1", sh = "echo waiting; exec sleep 20")
        val start = System.nanoTime()
        shouldThrow<ThurinException> { LinuxSecretServiceStore(tool, timeoutMillis = 500).get("x") }.message shouldContain "timed out"
        (System.nanoTime() - start) / 1_000_000 shouldBeLessThan 10_000
    }

    test("secret-tool output is read, and a silent failure means not found") {
        LinuxSecretServiceStore(script(cmd = "<nul set /p =value\r\nexit /b 0", sh = "printf value")).get("x") shouldBe "value"
        LinuxSecretServiceStore(script(cmd = "exit /b 1", sh = "exit 1")).get("x") shouldBe null
        shouldThrow<ThurinException> {
            LinuxSecretServiceStore(script(cmd = "echo no bus>&2\r\nexit /b 1", sh = "echo no bus >&2; exit 1")).get("x")
        }.message shouldContain "no bus"
    }

    test("unexpected errors don't show messages that could quote a secret") {
        describeUnexpected(IllegalArgumentException("Invalid environment variable value: s3cret")) shouldNotContain "s3cret"
        describeUnexpected(IOException("disk full")) shouldContain "disk full"
        describeUnexpected(OutOfMemoryError()) shouldContain "memory"
    }
})
