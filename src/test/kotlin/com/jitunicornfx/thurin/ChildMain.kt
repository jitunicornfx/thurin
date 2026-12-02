package com.jitunicornfx.thurin

import kotlin.system.exitProcess

/** Tiny program used as the "MCP server" in launch tests. */
object ChildMain {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.getOrNull(0)) {
            "env" -> print(System.getenv(args[1]) ?: "<unset>")
            "exit" -> exitProcess(args[1].toInt())
            "echo-stdin" -> System.`in`.copyTo(System.out)
            "args" -> print(args.drop(1).joinToString("|"))
        }
        System.out.flush()
    }
}
