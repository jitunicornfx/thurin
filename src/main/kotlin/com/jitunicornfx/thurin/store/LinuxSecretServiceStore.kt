package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.launch.CommandResolver
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path

/**
 * freedesktop Secret Service (GNOME Keyring, or KDE Wallet 5.97+ which implements the same
 * D-Bus API) through libsecret's `secret-tool`. Secrets travel over stdin/stdout, never argv.
 */
class LinuxSecretServiceStore internal constructor(private val secretTool: Path) : CredentialStore {
    override val description = "Secret Service (GNOME Keyring / KDE Wallet)"

    private class Result(val exit: Int, val stdout: ByteArray, val stderr: String)

    private fun run(vararg args: String, input: ByteArray? = null): Result {
        val process = ProcessBuilder(listOf(secretTool.toString()) + args).start()
        try {
            process.outputStream.use { out -> input?.let { out.write(it) } }
            val stdout = process.inputStream.readAllBytes()
            val stderr = process.errorStream.readAllBytes().toString(Charsets.UTF_8)
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw ThurinException("secret-tool timed out")
            }
            return Result(process.exitValue(), stdout, stderr.trim())
        } finally {
            input?.fill(0)
        }
    }

    private fun attrs(name: String) = arrayOf("service", CredentialStore.NAMESPACE, "account", name)

    override fun put(name: String, secret: String) {
        requireSecretSize(secret)
        val r = run("store", "--label=thurin: $name", *attrs(name), input = secret.toByteArray(Charsets.UTF_8))
        if (r.exit != 0) throw ThurinException("secret-tool could not store '$name': ${r.stderr}")
    }

    override fun get(name: String): String? {
        val r = run("lookup", *attrs(name))
        try {
            if (r.exit != 0) {
                if (r.stderr.isEmpty()) return null // not found
                throw ThurinException("secret-tool could not read '$name': ${r.stderr}")
            }
            return String(r.stdout, Charsets.UTF_8)
        } finally {
            r.stdout.fill(0)
        }
    }

    override fun delete(name: String): Boolean {
        if (get(name) == null) return false
        val r = run("clear", *attrs(name))
        if (r.exit != 0) throw ThurinException("secret-tool could not delete '$name': ${r.stderr}")
        return true
    }

    companion object {
        /** Returns a store if `secret-tool` exists and a Secret Service answers on the session bus. */
        fun probe(env: Map<String, String>): LinuxSecretServiceStore? {
            val tool = CommandResolver(env, windows = false, cwd = Path("/")).resolveOrNull("secret-tool") ?: return null
            val store = LinuxSecretServiceStore(tool)
            return try {
                // Missing items exit 1 silently; a missing service or bus reports an error on stderr.
                val r = store.run("lookup", "service", CredentialStore.NAMESPACE, "account", "__thurin_probe__")
                if (r.exit == 0 || r.stderr.isEmpty()) store else null
            } catch (_: Exception) {
                null
            }
        }
    }
}
