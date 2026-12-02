package com.jitunicornfx.thurin.migrate

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class WrapperSpec : FunSpec({
    fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    val insightidr = obj(
        """
        {
          "command": "java",
          "args": ["-jar", "C:\\MCP Servers\\rapid7-insightidr-mcp.jar", "--stdio"],
          "env": { "INSIGHTIDR_API_KEY": "fake-text-here-for-placeholder", "INSIGHTIDR_REGION": "us" }
        }
        """,
    )

    test("stdio entry is wrapped exactly like the documented example") {
        val wrapped = Wrapper.wrapStdio(insightidr, "C:\\thurin\\thurin.exe", mapOf("INSIGHTIDR_API_KEY" to "insightidr-uuid"))
        wrapped shouldBe obj(
            """
            {
              "command": "C:\\thurin\\thurin.exe",
              "args": ["launch", "--unhide", "INSIGHTIDR_API_KEY=insightidr-uuid", "--",
                       "java", "-jar", "C:\\MCP Servers\\rapid7-insightidr-mcp.jar", "--stdio"],
              "env": { "INSIGHTIDR_REGION": "us" }
            }
            """,
        )
        wrapped.keys.toList() shouldBe listOf("command", "args", "env")
    }

    test("env is removed when every variable moved, and unknown keys stay") {
        val entry = obj("""{"command":"node","args":["s.js"],"env":{"TOKEN":"x"},"disabled":false}""")
        val wrapped = Wrapper.wrapStdio(entry, "/usr/local/bin/thurin", mapOf("TOKEN" to "n-1"))
        wrapped.keys.toList() shouldBe listOf("command", "args", "disabled")
    }

    test("an already wrapped entry gains extra --unhide pairs and keeps its target") {
        val once = Wrapper.wrapStdio(insightidr, "/opt/thurin", mapOf("INSIGHTIDR_API_KEY" to "a"))
        val withNew = JsonObject(once + ("env" to obj("""{"INSIGHTIDR_REGION":"us","OTHER_TOKEN":"t"}""")))
        val twice = Wrapper.wrapStdio(withNew, "/somewhere/else", mapOf("OTHER_TOKEN" to "b"))
        val spec = Wrapper.parseLaunchArgs(McpEntry.args(twice))!!
        spec.unhide shouldBe listOf("INSIGHTIDR_API_KEY" to "a", "OTHER_TOKEN" to "b")
        spec.target.first() shouldBe "java"
        McpEntry.command(twice) shouldBe "/opt/thurin"
    }

    test("launch args parser rejects malformed lists") {
        Wrapper.parseLaunchArgs(listOf("launch", "--unhide", "A=b", "java")) shouldBe null
        Wrapper.parseLaunchArgs(listOf("launch", "--unhide", "noequals", "--", "java")) shouldBe null
        Wrapper.parseLaunchArgs(listOf("launch", "--")) shouldBe null
        Wrapper.parseLaunchArgs(listOf("launch", "--unhide=A=b", "--", "x"))!!.unhide shouldBe listOf("A" to "b")
    }

    test("http entry moves secret headers into a thurin headersHelper") {
        val entry = obj("""{"type":"http","url":"https://x","headers":{"Authorization":"Bearer abc","X-Trace":"on"}}""")
        val wrapped = Wrapper.wrapHttp(entry, "C:\\Program Files\\thurin\\thurin.exe", mapOf("Authorization" to "remote-1"))
        McpEntry.headers(wrapped) shouldBe mapOf("X-Trace" to "on")
        val helper = McpEntry.headersHelper(wrapped)!!
        helper shouldBe "\"C:/Program Files/thurin/thurin.exe\" headers --header \"Authorization={{remote-1}}\""
        val parsed = Wrapper.parseHeadersHelper(helper)!!
        parsed.thurinPath shouldBe "C:/Program Files/thurin/thurin.exe"
        parsed.headers shouldBe listOf("Authorization" to "{{remote-1}}")
    }

    test("non-thurin helpers are not parsed as thurin helpers") {
        Wrapper.parseHeadersHelper("/usr/bin/get-token --x") shouldBe null
        Wrapper.parseHeadersHelper("\"unterminated") shouldBe null
        Wrapper.parseHeadersHelper("thurin headers --header A={{b}}") shouldNotBe null
    }
})
