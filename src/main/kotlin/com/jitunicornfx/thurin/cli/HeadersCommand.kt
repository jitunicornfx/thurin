package com.jitunicornfx.thurin.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.jitunicornfx.thurin.CredentialNotFoundException
import com.jitunicornfx.thurin.ThurinContext
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.migrate.Wrapper
import com.jitunicornfx.thurin.secrets.CredentialNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Prints HTTP headers as a JSON object for Claude Code's `headersHelper`. */
class HeadersCommand(private val ctx: ThurinContext) : CliktCommand(name = "headers") {
    private val headers by option(
        "--header", metavar = "NAME=TEMPLATE",
        help = "Header to emit; {{credential-name}} in TEMPLATE is replaced with the stored secret (repeatable).",
    ).multiple(required = true)

    override fun help(context: Context) =
        "Print HTTP headers with credentials filled in, as JSON (for Claude Code's headersHelper)."

    override fun run() {
        val out = LinkedHashMap<String, JsonPrimitive>()
        for (raw in headers) {
            val (name, template) = Wrapper.splitPair(raw) ?: throw ThurinException("--header expects NAME=TEMPLATE")
            if (!TOKEN.matches(name)) throw ThurinException("'${name.take(64)}' is not a valid HTTP header name")
            if (out.keys.any { it.equals(name, ignoreCase = true) }) throw ThurinException("header $name is given more than once")
            var value = template
            for (cred in Wrapper.placeholders(template).distinct()) {
                CredentialNames.requireValid(cred)
                val secret = ctx.store.get(cred) ?: throw CredentialNotFoundException(cred)
                value = value.replace(Wrapper.placeholder(cred), secret)
            }
            // A CR/LF in a header value would let a stored secret inject extra headers.
            if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
                throw ThurinException("the value for header $name contains a line break; refusing to emit it")
            }
            out[name] = JsonPrimitive(value)
        }
        echo(JsonObject(out).toString())
    }

    private companion object {
        val TOKEN = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]{1,128}$")
    }
}
