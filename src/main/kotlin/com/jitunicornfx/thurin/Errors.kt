package com.jitunicornfx.thurin

import com.github.ajalt.clikt.core.CliktError

/** Exit codes used by thurin. `launch` otherwise returns the wrapped server's exit code. */
object ExitCodes {
    const val OK = 0
    const val FAILURE = 1
    const val CREDENTIAL_NOT_FOUND = 2
    const val NO_CREDENTIAL_MANAGER = 3
    const val CONFIG_CHANGED = 4
    const val CANNOT_EXECUTE = 126
    const val COMMAND_NOT_FOUND = 127
}

/** Base error: printed to stderr by Clikt. Messages never contain secret values. */
open class ThurinException(message: String, exitCode: Int = ExitCodes.FAILURE) :
    CliktError("thurin: $message", statusCode = exitCode)

class CredentialManagerUnavailableException(detail: String? = null) : ThurinException(
    "No Credential Manager available (Windows Credential Manager, macOS Keychain, KDE Wallet or GNOME Keyring)" +
        " - thurin cannot store secrets securely and will not fall back to a file." +
        (detail?.let { " Detail: $it" } ?: ""),
    ExitCodes.NO_CREDENTIAL_MANAGER,
)

class CredentialNotFoundException(name: String) : ThurinException(
    "credential '$name' was not found in the Credential Manager",
    ExitCodes.CREDENTIAL_NOT_FOUND,
)

class ConfigChangedException(path: String) : ThurinException(
    "$path changed while thurin was working on it. Quit Claude Code / Claude Desktop and run the command again.",
    ExitCodes.CONFIG_CHANGED,
)
