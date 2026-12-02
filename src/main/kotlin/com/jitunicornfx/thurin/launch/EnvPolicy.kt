package com.jitunicornfx.thurin.launch

import com.jitunicornfx.thurin.ThurinException

/** Rules for what `launch` may inject and run. */
object EnvPolicy {
    private val NAME = Regex("^[A-Za-z_][A-Za-z0-9_]{0,127}$")

    /** Variables that change how programs load code or find executables. Never set from a secret. */
    private val DENIED = setOf(
        "PATH", "PATHEXT", "COMSPEC", "SYSTEMROOT", "WINDIR", "PSMODULEPATH",
        "NODE_OPTIONS", "NODE_PATH", "NODE_EXTRA_CA_CERTS",
        "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH", "JAVA_HOME",
        "PYTHONPATH", "PYTHONSTARTUP", "PYTHONHOME", "PYTHONINSPECT",
        "PERL5OPT", "PERL5LIB", "PERLLIB", "RUBYOPT", "RUBYLIB", "GEM_PATH",
        "BASH_ENV", "ENV", "IFS", "SHELL", "SHELLOPTS", "PS4", "PROMPT_COMMAND",
        "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TMP", "TEMP", "TMPDIR",
    )
    private val DENIED_PREFIXES = listOf("LD_", "DYLD_")

    /** Characters cmd.exe interprets even inside quotes; refused in args to .bat/.cmd targets. */
    private val BATCH_META = charArrayOf('&', '|', '<', '>', '^', '%', '"', '\n', '\r', '\u0000')

    fun checkVariable(name: String) {
        if (!NAME.matches(name)) throw ThurinException("'${name.take(64)}' is not a valid environment variable name")
        val upper = name.uppercase()
        if (upper in DENIED || DENIED_PREFIXES.any { upper.startsWith(it) }) {
            throw ThurinException("refusing to set $name from a credential: it can change how programs load code")
        }
    }

    /**
     * Windows runs .bat/.cmd through cmd.exe, which re-parses the command line. Arguments with
     * metacharacters could inject commands (BatBadBut), so they are refused outright.
     */
    fun checkBatchArgs(args: List<String>) {
        args.forEachIndexed { i, a ->
            if (a.any { it in BATCH_META }) {
                throw ThurinException(
                    "argument ${i + 1} for a .bat/.cmd target contains a cmd.exe metacharacter (& | < > ^ % \" or newline); refusing to run it",
                )
            }
        }
    }

    fun checkNoNul(args: List<String>) {
        if (args.any { it.contains('\u0000') }) throw ThurinException("arguments must not contain NUL characters")
    }
}
