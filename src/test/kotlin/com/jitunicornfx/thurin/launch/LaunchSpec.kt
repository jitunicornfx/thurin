package com.jitunicornfx.thurin.launch

import com.github.ajalt.clikt.testing.test
import com.jitunicornfx.thurin.ChildMain
import com.jitunicornfx.thurin.ExitCodes
import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.cli.thurinCli
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.testContext
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class LaunchSpec : FunSpec({
    val cred = "srv-123e4567-e89b-42d3-a456-426614174000"
    val windows = Os.current() == Os.WINDOWS
    val java = Path(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java").toString()
    val classpath = System.getProperty("java.class.path")

    class Run(val status: Int, val stdout: String, val childOut: String, val stderr: String)

    fun launch(vararg args: String, stdin: String = "", store: InMemoryCredentialStore = InMemoryCredentialStore().apply { put(cred, "s3cr3t value") }): Run {
        val dir = newTempDir()
        val out = dir.resolve("out")
        val inFile = dir.resolve("in").also { it.writeText(stdin) }
        val runner = ChildProcessRunner(configureIo = {
            it.redirectOutput(out.toFile())
            it.redirectError(dir.resolve("err").toFile())
            it.redirectInput(inFile.toFile())
        })
        val result = thurinCli(testContext(home = dir, store = store, childRunner = runner)).test(listOf("launch") + args)
        val childOut = if (out.toFile().exists()) out.readText() else ""
        return Run(result.statusCode, result.stdout, childOut, result.stderr)
    }

    val child = arrayOf(java, "-cp", classpath, ChildMain::class.java.name)

    test("injects the credential into the child's environment") {
        val r = launch("--unhide", "MY_TOKEN=$cred", "--", *child, "env", "MY_TOKEN")
        withClue(r.stderr) { r.status shouldBe 0 }
        r.childOut shouldBe "s3cr3t value"
        r.stdout shouldBe "" // thurin itself writes nothing to stdout
    }

    test("passes the child's exit code through") {
        launch("--", *child, "exit", "7").status shouldBe 7
    }

    test("passes stdin and stdout through byte for byte") {
        val payload = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\né中"
        val r = launch("--", *child, "echo-stdin", stdin = payload)
        r.childOut shouldBe payload
    }

    test("arguments that look like npm scopes or options reach the child untouched") {
        val r = launch("--", *child, "args", "@modelcontextprotocol/server-x", "--stdio", "-y")
        r.childOut shouldBe "@modelcontextprotocol/server-x|--stdio|-y"
    }

    test("a missing credential exits 2 without starting the server") {
        val r = launch("--unhide", "MY_TOKEN=$cred", "--", *child, "env", "MY_TOKEN", store = InMemoryCredentialStore())
        r.status shouldBe ExitCodes.CREDENTIAL_NOT_FOUND
        r.childOut shouldBe ""
        r.stderr shouldContain cred
    }

    test("dangerous variables and bad credential names are refused") {
        launch("--unhide", "LD_PRELOAD=$cred", "--", *child).status shouldBe 1
        launch("--unhide", "NODE_OPTIONS=$cred", "--", *child).status shouldBe 1
        launch("--unhide", "Path=$cred", "--", *child).status shouldBe 1
        launch("--unhide", "OK=not-a-credential", "--", *child).status shouldBe 1
        launch("--unhide", "1BAD=$cred", "--", *child).status shouldBe 1
    }

    test("nothing after the server command is parsed by thurin, even without --") {
        val r = launch(*child, "args", "--unhide", "X=y", "--help")
        withClue(r.stderr) { r.status shouldBe 0 }
        r.childOut shouldBe "--unhide|X=y|--help"
    }

    test("an unknown command exits 127") {
        launch("--", "definitely-not-a-real-command-xyz").status shouldBe ExitCodes.COMMAND_NOT_FOUND
    }

    test("cmd.exe metacharacters are refused for .bat/.cmd targets").config(enabled = windows) {
        val bin = newTempDir()
        bin.resolve("fake.cmd").writeText("@echo off\r\necho hi\r\n")
        val runner = ChildProcessRunner()
        val ctx = testContext(env = mapOf("PATH" to bin.toString(), "PATHEXT" to ".EXE;.CMD"), childRunner = runner)
        val r = thurinCli(ctx).test(listOf("launch", "--", "fake", "a&calc"))
        r.statusCode shouldBe 1
        r.stderr shouldContain "metacharacter"
    }
})

class CommandResolverSpec : FunSpec({
    fun exe(dir: Path, name: String): Path = dir.resolve(name).also {
        it.writeText("#!/bin/sh\n")
        it.toFile().setExecutable(true)
    }

    test("windows: bare names resolve through PATH with PATHEXT, never the current directory") {
        val bin = newTempDir()
        val cwd = newTempDir()
        exe(bin, "npx.cmd")
        exe(cwd, "evil.exe")
        val r = CommandResolver(mapOf("Path" to "relative;;$bin", "PATHEXT" to ".COM;.EXE;.BAT;.CMD;.JS"), windows = true, cwd = cwd)
        r.resolveOrNull("npx") shouldBe bin.resolve("npx.cmd").toAbsolutePath()
        r.resolveOrNull("evil") shouldBe null
        CommandResolver.isBatchFile(bin.resolve("npx.cmd")) shouldBe true
    }

    test("windows: only executable extensions are considered even if PATHEXT lists more") {
        val bin = newTempDir()
        exe(bin, "script.js")
        CommandResolver(mapOf("PATH" to bin.toString(), "PATHEXT" to ".JS"), windows = true, cwd = bin).resolveOrNull("script") shouldBe null
    }

    test("explicit paths are resolved against the working directory") {
        val dir = newTempDir()
        val tool = exe(dir, "tool")
        CommandResolver(emptyMap(), windows = false, cwd = dir).resolveOrNull("./tool") shouldBe tool.toAbsolutePath()
        CommandResolver(emptyMap(), windows = false, cwd = dir).resolveOrNull(tool.toString()) shouldBe tool.toAbsolutePath()
    }

    test("posix: relative PATH entries are ignored").config(enabled = Os.current() != Os.WINDOWS) {
        val dir = newTempDir()
        exe(dir, "tool")
        CommandResolver(mapOf("PATH" to ".:relative"), windows = false, cwd = dir).resolveOrNull("tool") shouldBe null
        CommandResolver(mapOf("PATH" to dir.toString()), windows = false, cwd = dir).resolveOrNull("tool") shouldBe dir.resolve("tool")
    }
})
