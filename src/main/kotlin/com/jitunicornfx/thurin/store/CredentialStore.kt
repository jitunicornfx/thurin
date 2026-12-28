package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.ThurinException

/**
 * A secret store backed by the OS Credential Manager. Every item lives in the `thurin`
 * namespace (service / target prefix), so thurin can never read other applications' secrets.
 */
interface CredentialStore {
    /** Human-readable backend name, for example "Windows Credential Manager". */
    val description: String

    /** Creates or replaces the secret stored under [name]. */
    fun put(name: String, secret: String)

    /** Returns the secret, or null if nothing is stored under [name]. */
    fun get(name: String): String?

    /** Deletes the secret. Returns false if it did not exist. */
    fun delete(name: String): Boolean

    fun exists(name: String): Boolean = get(name) != null

    companion object {
        const val NAMESPACE = "thurin"

        /** Upper bound shared by all backends; Windows Credential Manager allows 2560 bytes. */
        const val MAX_SECRET_BYTES = 2560
    }
}

/** Why [secret] can't be stored, or null. */
internal fun secretSizeProblem(secret: String): String? {
    val size = secret.toByteArray(Charsets.UTF_8).size
    return if (size in 1..CredentialStore.MAX_SECRET_BYTES) {
        null
    } else {
        "a secret must be between 1 and ${CredentialStore.MAX_SECRET_BYTES} bytes (this one is $size)"
    }
}

internal fun requireSecretSize(secret: String) {
    secretSizeProblem(secret)?.let { throw ThurinException(it) }
}
