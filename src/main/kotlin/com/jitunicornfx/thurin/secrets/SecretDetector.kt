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

    /** URL parameters such as `api-version` or `project_id` are too common to report. */
    private val URL_KEYWORDS = KEYWORDS - setOf("API", "ID", "DATABASE")

    /** Words that also match as a suffix of a longer word, e.g. ACCESSTOKEN or CLIENTSECRET. */
    private val SUFFIXES = listOf("TOKEN", "SECRET", "PASSWORD", "APIKEY", "ACCESSKEY", "SECRETKEY")

    private val CAMEL = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
    private val SEPARATORS = Regex("[^A-Za-z0-9]+")

    /** `${VAR}` or `${VAR:-default}` anywhere in a value: Claude fills these in, thurin can't. */
    private val REFERENCE = Regex("""\$\{[A-Za-z_][A-Za-z0-9_]*(:-[^}]*)?\}""")
    private val WHOLE_REFERENCE = Regex("""^\$\{[^}]+\}$""")
    private val THURIN_PLACEHOLDER = Regex("""^\{\{[^}]+\}\}$""")

    private val ASSIGNMENT = Regex("""^([A-Za-z_][A-Za-z0-9_.-]*)=(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val HEADER = Regex("""^([A-Za-z][A-Za-z0-9-]*):\s*(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val URL = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://.*$""", RegexOption.DOT_MATCHES_ALL)
    private val URL_PASSWORD = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://[^/?#@]*:([^/?#@]+)@""")

    fun words(name: String): List<String> =
        name.split(SEPARATORS).flatMap { it.split(CAMEL) }.filter { it.isNotEmpty() }.map { it.uppercase() }

    fun isSensitiveName(name: String): Boolean = matches(name, KEYWORDS)

    private fun matches(name: String, keywords: Set<String>): Boolean = words(name).any { word ->
        word in keywords || SUFFIXES.any { word.length > it.length && word.endsWith(it) }
    }

    /** Values worth migrating: not blank, no `${VAR}` reference, not already a thurin placeholder. */
    fun isMigratableValue(value: String): Boolean =
        value.isNotBlank() && !REFERENCE.containsMatchIn(value) &&
            !WHOLE_REFERENCE.matches(value.trim()) && !THURIN_PLACEHOLDER.matches(value.trim())

    fun isSecret(name: String, value: String): Boolean = isSensitiveName(name) && isMigratableValue(value)

    /**
     * Finds command-line arguments that appear to carry a secret: `--api-key=abc`, `--token abc`,
     * `-e API_KEY=abc`, `--header "Authorization: Bearer abc"` or a URL with a secret in it. These
     * can't be migrated automatically, so callers report them as warnings.
     * Returns names only, never the values.
     */
    fun secretLookingArgs(args: List<String>): List<String> {
        val found = mutableListOf<String>()
        args.forEachIndexed { i, arg ->
            if (!arg.startsWith("-")) {
                found += embeddedSecrets(arg)
                return@forEachIndexed
            }
            val option = arg.trimStart('-').substringBefore('=')
            val inlineValue = if (arg.contains('=')) arg.substringAfter('=') else null
            if (option.isNotEmpty() && isSensitiveName(option)) {
                val value = inlineValue ?: args.getOrNull(i + 1)?.takeUnless { it.startsWith("-") }
                if (value != null && isMigratableValue(value)) found += arg.substringBefore('=')
            } else if (inlineValue != null) {
                found += embeddedSecrets(inlineValue)
            }
        }
        return found.distinct()
    }

    /** Names of URL parameters that carry a secret, plus "URL password" for `user:password@host`. */
    fun secretLookingUrlParts(url: String): List<String> {
        if (!URL.matches(url)) return emptyList()
        val password = URL_PASSWORD.find(url)?.groupValues?.get(1)
        val parameters = url.substringAfter('?', "").substringBefore('#').split('&')
            .filter { it.contains('=') }
            .map { it.substringBefore('=') to it.substringAfter('=') }
            .filter { (name, value) -> matches(name, URL_KEYWORDS) && isMigratableValue(value) }
            .map { (name, _) -> name }
        return (listOfNotNull(password?.takeIf(::isMigratableValue)?.let { "URL password" }) + parameters).distinct()
    }

    private fun embeddedSecrets(value: String): List<String> {
        if (URL.matches(value)) return secretLookingUrlParts(value)
        ASSIGNMENT.matchEntire(value)?.let { m ->
            val (name, inner) = m.destructured
            return if (isSecret(name, inner)) listOf(name) else embeddedSecrets(inner)
        }
        HEADER.matchEntire(value)?.let { m ->
            val (name, inner) = m.destructured
            if (isSecret(name, inner)) return listOf(name)
        }
        return emptyList()
    }
}
