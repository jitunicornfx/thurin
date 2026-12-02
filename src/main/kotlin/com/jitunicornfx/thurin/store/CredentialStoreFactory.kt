package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.CredentialManagerUnavailableException
import com.jitunicornfx.thurin.Os

object CredentialStoreFactory {
    /**
     * Picks the Credential Manager for this OS, or throws [CredentialManagerUnavailableException].
     * There is deliberately no file-based fallback and no environment override.
     */
    fun create(os: Os, env: Map<String, String>): CredentialStore = when (os) {
        Os.WINDOWS -> load("Windows Credential Manager") { WindowsCredentialStore() }
        Os.MAC -> load("macOS Keychain") { MacKeychainStore() }
        Os.LINUX -> LinuxSecretServiceStore.probe(env)
            ?: throw CredentialManagerUnavailableException(
                "no freedesktop Secret Service (GNOME Keyring / KDE Wallet) reachable through `secret-tool`",
            )
        Os.OTHER -> throw CredentialManagerUnavailableException("unsupported operating system ${System.getProperty("os.name")}")
    }

    private inline fun load(what: String, block: () -> CredentialStore): CredentialStore = try {
        block()
    } catch (e: CredentialManagerUnavailableException) {
        throw e
    } catch (e: Throwable) {
        throw CredentialManagerUnavailableException("$what could not be loaded: ${e.message}")
    }
}
