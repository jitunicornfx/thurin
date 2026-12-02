package com.jitunicornfx.thurin

import com.jitunicornfx.thurin.launch.ChildProcessRunner
import com.jitunicornfx.thurin.store.CredentialStore
import com.jitunicornfx.thurin.update.ReleaseSource
import com.jitunicornfx.thurin.util.Console
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** In-memory store for tests. [failOnPut] makes the n-th put (1-based) throw. */
class InMemoryCredentialStore(private val failOnPut: Int? = null) : CredentialStore {
    val items = linkedMapOf<String, String>()
    private var puts = 0
    override val description = "in-memory test store"

    override fun put(name: String, secret: String) {
        puts++
        if (puts == failOnPut) throw ThurinException("simulated store failure")
        items[name] = secret
    }

    override fun get(name: String): String? = items[name]
    override fun delete(name: String): Boolean = items.remove(name) != null
}

class FakeConsole(var confirmAnswer: Boolean = true, var secret: String? = null) : Console {
    val prompts = mutableListOf<String>()
    override fun confirm(prompt: String): Boolean {
        prompts += prompt
        return confirmAnswer
    }

    override fun readSecret(prompt: String): CharArray? {
        prompts += prompt
        return secret?.toCharArray()
    }
}

class FakeReleaseSource(var tag: String? = null) : ReleaseSource {
    var calls = 0
    override fun latestTag(): String? {
        calls++
        return tag
    }
}

fun newTempDir(prefix: String = "thurin-test"): Path = Files.createTempDirectory(prefix)

/**
 * The real environment (for PATH) with every config-location variable pointed into [home], so
 * tests can never discover or read the developer's real Claude configs.
 */
fun isolatedEnv(home: Path): Map<String, String> =
    System.getenv().filterKeys {
        it.uppercase() !in setOf("THURIN_NO_UPDATE_CHECK", "CLAUDE_CONFIG_DIR", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME")
    } + mapOf(
        "APPDATA" to home.resolve("AppData/Roaming").toString(),
        "LOCALAPPDATA" to home.resolve("AppData/Local").toString(),
        "XDG_CONFIG_HOME" to home.resolve(".config").toString(),
    )

fun testContext(
    home: Path = newTempDir(),
    store: CredentialStore = InMemoryCredentialStore(),
    console: Console = FakeConsole(),
    stdin: String = "",
    env: Map<String, String> = isolatedEnv(home),
    releaseSource: ReleaseSource = FakeReleaseSource(),
    clock: Clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC),
    self: Path? = null,
    childRunner: ChildProcessRunner = ChildProcessRunner(),
    storeProvider: (() -> CredentialStore)? = null,
    os: Os = Os.current(),
) = ThurinContext(
    os = os,
    env = env,
    home = home,
    cwd = home,
    console = console,
    stdin = { ByteArrayInputStream(stdin.toByteArray()) },
    clock = clock,
    storeProvider = storeProvider ?: { store },
    releaseSource = releaseSource,
    selfExecutable = { self },
    childRunner = childRunner,
)

val INSIGHTIDR_CONFIG = """
{
  "numStartups": 5,
  "mcpServers": {
    "insightidr": {
      "command": "java",
      "args": [
        "-jar",
        "C:\\MCP Servers\\rapid7-insightidr-mcp.jar",
        "--stdio"
      ],
      "env": {
        "INSIGHTIDR_API_KEY": "fake-text-here-for-placeholder",
        "INSIGHTIDR_REGION": "us"
      }
    },
    "plain": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-everything"]
    }
  },
  "projects": {
    "/work/app": {
      "mcpServers": {
        "remote": {
          "type": "http",
          "url": "https://mcp.example.com/mcp",
          "headers": {
            "Authorization": "Bearer abc123",
            "X-Trace": "on"
          }
        }
      }
    }
  }
}
""".trimIndent() + "\n"
