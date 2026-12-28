package com.jitunicornfx.thurin

import java.io.File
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
            // Starts a "stubborn" child, which writes its pid to the file args[1], then waits.
            "launcher" -> {
                val info = ProcessHandle.current().info()
                ProcessBuilder(info.command().get(), "-cp", System.getProperty("java.class.path"), ChildMain::class.java.name, "stubborn", args[1])
                    .inheritIO().start()
                Thread.sleep(60_000)
            }
            // Ignores a polite request to stop: its shutdown hook outlasts any test.
            "stubborn" -> {
                Runtime.getRuntime().addShutdownHook(Thread { Thread.sleep(60_000) })
                val file = File(args[1])
                File(file.path + ".tmp").apply { writeText(ProcessHandle.current().pid().toString()) }.renameTo(file)
                Thread.sleep(60_000)
            }
        }
        System.out.flush()
    }
}
