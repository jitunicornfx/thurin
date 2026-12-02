package com.jitunicornfx.thurin.util

/** Interactive prompts. Prompts go to stderr so stdout stays machine-readable. */
interface Console {
    /** Returns false when there is no interactive terminal. */
    fun confirm(prompt: String): Boolean

    /** Reads a secret without echo, or returns null when there is no interactive terminal. */
    fun readSecret(prompt: String): CharArray?
}

class SystemConsole : Console {
    override fun confirm(prompt: String): Boolean {
        val console = System.console() ?: return false
        System.err.print("$prompt [y/N] ")
        System.err.flush()
        val answer = console.readLine()?.trim()?.lowercase() ?: return false
        return answer == "y" || answer == "yes"
    }

    override fun readSecret(prompt: String): CharArray? {
        val console = System.console() ?: return null
        System.err.print(prompt)
        System.err.flush()
        return console.readPassword()
    }
}
