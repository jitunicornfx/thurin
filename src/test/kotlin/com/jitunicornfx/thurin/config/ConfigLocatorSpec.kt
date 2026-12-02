package com.jitunicornfx.thurin.config

import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.newTempDir
import com.jitunicornfx.thurin.testContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ConfigLocatorSpec : FunSpec({
    fun write(p: Path): Path = p.also {
        it.parent.createDirectories()
        it.writeText("{\"mcpServers\":{}}\n")
    }

    test("windows: finds Desktop configs in %APPDATA%, MSIX packages and Claude-Data install folders") {
        val home = newTempDir()
        val local = home.resolve("AppData/Local")
        val roaming = write(home.resolve("AppData/Roaming/Claude/claude_desktop_config.json"))
        val msix = write(local.resolve("Packages/Claude_abc123/LocalCache/Roaming/Claude/claude_desktop_config.json"))
        val dataB = write(local.resolve("Claude-Data/claude_zzz/claude_desktop_config.json"))
        val dataA = write(local.resolve("Claude-Data/claude_pzs8sxrjxfjjc/claude_desktop_config.json"))
        // Not picked up: other folder names, backup copies, and a file named like an install folder.
        write(local.resolve("Claude-Data/other_x/claude_desktop_config.json"))
        write(local.resolve("Claude-Data/claude_pzs8sxrjxfjjc/claude_desktop_config - Copy.json.bak"))
        write(local.resolve("Claude-Data/claude_file"))

        val targets = ConfigLocator(testContext(home = home, os = Os.WINDOWS)).locate()

        targets.filter { it.kind == ConfigKind.CLAUDE_DESKTOP }.map { it.path }
            .shouldContainExactly(roaming, msix, dataA, dataB)
    }

    test("windows: a Claude-Data install folder without a config is skipped") {
        val home = newTempDir()
        home.resolve("AppData/Local/Claude-Data/claude_empty").createDirectories()
        ConfigLocator(testContext(home = home, os = Os.WINDOWS)).locate().map { it.path }.shouldContainExactly()
    }
})
