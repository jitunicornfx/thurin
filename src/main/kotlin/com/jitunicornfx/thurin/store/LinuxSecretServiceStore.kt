package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.launch.CommandResolver
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.Path

/**
 * freedesktop Secret Service (GNOME Keyring, or KDE Wallet 5.97+ which implements the same
 * D-Bus API) through libsecret's `secret-tool`. Secrets travel over stdin/stdout, never argv.
 */
class LinuxSecretServiceStore internal constructor(
    private val secretTool: Path,
    /** Long enough for someone to answer the keyring's unlock prompt. */
    private val timeoutMillis: Long = 120_000,
) : CredentialStore {
    override val description = "Secret Service (GNOME Keyring / KDE Wallet)"

    private class Result(val exit: Int, val stdout: ByteArray, val stderr: String)

    private fun run(vararg args: String, input: ByteArray? = null): Result {
        val process = ProcessBuilder(listOf(secretTool.toString()) + args).start()
        try {
            // Read on other threads: a hung secret-tool keeps its output open, so reading here
            // would block forever and the timeout would never apply.
            val stdout = readAsync(process.inputStream)
            val stderr = readAsync(process.errorStream)
            try {
                process.outputStream.use { out -> input?.let { out.write(it) } }
            } catch (_: IOException) {
                // It exited without reading; the exit code and stderr say why.
            }
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                throw ThurinException("secret-tool timed out")
            }
            return Result(process.exitValue(), stdout.get(), stderr.get().toString(Charsets.UTF_8).trim())
        } finally {
            input?.fill(0)
        }
    }

    private fun readAsync(stream: InputStream): Future<ByteArray> =
        FutureTask { stream.readAllBytes() }.also { thread(isDaemon = true, name = "thurin-secret-tool") { it.run() } }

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
