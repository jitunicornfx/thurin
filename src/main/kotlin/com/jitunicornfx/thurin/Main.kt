package com.jitunicornfx.thurin

import com.github.ajalt.clikt.core.main
import com.jitunicornfx.thurin.cli.thurinCli
import java.io.IOException
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    try {
        thurinCli(ThurinContext.system()).main(args)
    } catch (e: Throwable) {
        System.err.println("thurin: ${describeUnexpected(e)}")
        exitProcess(ExitCodes.FAILURE)
    }
}

/**
 * One line for an error no command handled. Messages are only shown for I/O errors, which name
 * paths: others can quote a secret (the JDK does, for an environment value it rejects).
 */
internal fun describeUnexpected(e: Throwable): String = when (e) {
    is OutOfMemoryError -> "ran out of memory; is one of the Claude config files very large?"
    is IOException -> "${e.javaClass.simpleName}: ${e.message}"
    else -> "unexpected error (${e.javaClass.name}). Please report it at https://github.com/${BuildInfo.REPOSITORY}/issues"
}
