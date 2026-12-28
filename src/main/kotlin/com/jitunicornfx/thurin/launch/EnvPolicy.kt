package com.jitunicornfx.thurin.launch

import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.secrets.SecretDetector

/**
 * Rules for what `launch` may inject and run. The `...Problem` functions describe why something
 * is refused (or return null), so `migrate-secrets` can leave alone what `launch` would reject.
 */
object EnvPolicy {
    private val NAME = Regex("^[A-Za-z_][A-Za-z0-9_.-]{0,127}$")

    /** Variables that change how programs load code or find executables. Never set from a secret. */
    private val DENIED = setOf(
        "PATH", "PATHEXT", "COMSPEC", "SYSTEMROOT", "WINDIR", "PSMODULEPATH",
        "NODE_OPTIONS", "NODE_PATH", "NODE_EXTRA_CA_CERTS",
        "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH", "JAVA_HOME",
        "PYTHONPATH", "PYTHONSTARTUP", "PYTHONHOME", "PYTHONINSPECT",
        "PERL5OPT", "PERL5LIB", "PERLLIB", "RUBYOPT", "RUBYLIB", "GEM_PATH",
        "DOTNET_STARTUP_HOOKS", "GIT_SSH_COMMAND",
        "BASH_ENV", "ENV", "IFS", "SHELL", "SHELLOPTS", "PS4", "PROMPT_COMMAND",
        "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TMP", "TEMP", "TMPDIR",
    )

    /** Characters that stay special to cmd.exe even inside double quotes: refused. */
    private val BATCH_META = charArrayOf('%', '"', '\n', '\r')

    /** Characters that are literal inside double quotes, see [quoteBatchArgs]. */
    private val BATCH_QUOTABLE = charArrayOf('&', '|', '<', '>', '^')

    fun variableProblem(name: String): String? {
        if (!NAME.matches(name)) return "'${name.take(64)}' is not a valid environment variable name"
        val upper = name.uppercase()
        // Dynamic loader settings (LD_PRELOAD, ...) are refused, but LaunchDarkly also uses the
        // LD_ prefix: LD_API_KEY and LD_ACCESS_TOKEN are ordinary credentials.
        val loader = upper.startsWith("DYLD_") || (upper.startsWith("LD_") && !SecretDetector.isSensitiveName(upper))
        return if (upper in DENIED || loader) {
            "refusing to set $name from a credential: it can change how programs load code"
        } else {
            null
        }
    }

    fun checkVariable(name: String) {
        variableProblem(name)?.let { throw ThurinException(it) }
    }

    /**
     * Windows runs .bat/.cmd through cmd.exe, which re-parses the command line. Arguments that
     * quoting can't make safe could inject commands (BatBadBut), so they are refused outright.
     */
    fun batchArgProblem(args: List<String>): String? {
        val index = args.indexOfFirst { a -> a.any { it in BATCH_META } }
        return if (index < 0) null else "argument ${index + 1} for a .bat/.cmd target contains a cmd.exe metacharacter (% \" or newline)"
    }

    /**
     * Makes [args] safe for a .bat/.cmd target, or refuses them. The JDK only quotes arguments that
     * contain spaces, so `a&b` would reach cmd.exe bare and run `b`; it passes on arguments that
     * are already quoted as they are. A trailing backslash is doubled so it can't escape the quote.
     */
    fun quoteBatchArgs(args: List<String>): List<String> {
        batchArgProblem(args)?.let { throw ThurinException("$it; refusing to run it") }
        return args.map { arg ->
            if (arg.none { it in BATCH_QUOTABLE }) arg
            else "\"" + arg + "\\".repeat(arg.length - arg.trimEnd('\\').length) + "\""
        }
    }

    fun checkNoNul(args: List<String>) {
        if (args.any { it.contains('\u0000') }) throw ThurinException("arguments must not contain NUL characters")
    }
}
