package com.jitunicornfx.thurin.secrets

/**
 * Decides whether an environment variable or header name looks like it holds a credential.
 *
 * Names are split into words (on `_`, `-`, `.`, spaces and camelCase) and each word is compared
 * whole, so `CLIENT_ID` matches but `INSIGHTIDR_REGION` does not.
 */
object SecretDetector {
    /** Whole-word matches. */
    private val KEYWORDS = setOf(
        "API", "APIKEY", "KEY", "PASSWORD", "PASSWD", "PWD", "PASS", "SECRET", "ID", "TOKEN",
        "DATABASE", "AUTH", "AUTHORIZATION", "CREDENTIAL", "CREDENTIALS", "COOKIE", "PAT", "BEARER",
    )

    /** Words that also match as a suffix of a longer word, e.g. ACCESSTOKEN or CLIENTSECRET. */
    private val SUFFIXES = listOf("TOKEN", "SECRET", "PASSWORD", "APIKEY", "ACCESSKEY", "SECRETKEY")

    private val CAMEL = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
    private val SEPARATORS = Regex("[^A-Za-z0-9]+")
    private val REFERENCE = Regex("""^\$\{[^}]+\}$""")
    private val THURIN_PLACEHOLDER = Regex("""^\{\{[^}]+\}\}$""")

    fun words(name: String): List<String> =
        name.split(SEPARATORS).flatMap { it.split(CAMEL) }.filter { it.isNotEmpty() }.map { it.uppercase() }

    fun isSensitiveName(name: String): Boolean = words(name).any { word ->
        word in KEYWORDS || SUFFIXES.any { word.length > it.length && word.endsWith(it) }
    }

    /** Values worth migrating: not blank, not a `${VAR}` reference, not already a thurin placeholder. */
    fun isMigratableValue(value: String): Boolean =
        value.isNotBlank() && !REFERENCE.matches(value.trim()) && !THURIN_PLACEHOLDER.matches(value.trim())

    fun isSecret(name: String, value: String): Boolean = isSensitiveName(name) && isMigratableValue(value)

    /**
     * Finds command-line arguments that appear to carry a secret, such as `--api-key=abc` or
     * `--token abc`. These can't be migrated automatically, so callers report them as warnings.
     * Returns the option names only, never the values.
     */
    fun secretLookingArgs(args: List<String>): List<String> {
        val found = mutableListOf<String>()
        args.forEachIndexed { i, arg ->
            if (!arg.startsWith("-")) return@forEachIndexed
            val option = arg.trimStart('-').substringBefore('=')
            if (option.isEmpty() || !isSensitiveName(option)) return@forEachIndexed
            val inlineValue = arg.substringAfter('=', "")
            val nextValue = args.getOrNull(i + 1)?.takeUnless { it.startsWith("-") }
            val value = if (arg.contains('=')) inlineValue else nextValue
            if (value != null && isMigratableValue(value)) found += arg.substringBefore('=')
        }
        return found
    }
}
