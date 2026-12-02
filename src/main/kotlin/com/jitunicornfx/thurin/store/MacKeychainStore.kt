package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.CredentialManagerUnavailableException
import com.jitunicornfx.thurin.ThurinException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/**
 * macOS login Keychain via Security.framework generic-password calls (FFM API).
 * Service is `thurin`, account is the credential name.
 */
class MacKeychainStore : CredentialStore {
    override val description = "macOS Keychain"

    private val linker = Linker.nativeLinker()
    private val security = SymbolLookup.libraryLookup(
        "/System/Library/Frameworks/Security.framework/Security", Arena.global(),
    )
    private val coreFoundation = SymbolLookup.libraryLookup(
        "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", Arena.global(),
    )

    private val addGeneric = sec(
        "SecKeychainAddGenericPassword",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
    )
    private val findGeneric = sec(
        "SecKeychainFindGenericPassword",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    )
    private val freeContent = sec("SecKeychainItemFreeContent", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
    private val modifyItem = sec(
        "SecKeychainItemModifyAttributesAndData",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
    )
    private val deleteItem = sec("SecKeychainItemDelete", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    private val cfRelease: MethodHandle = linker.downcallHandle(
        coreFoundation.find("CFRelease").orElseThrow(), FunctionDescriptor.ofVoid(ADDRESS),
    )

    private fun sec(name: String, fd: FunctionDescriptor): MethodHandle =
        linker.downcallHandle(security.find(name).orElseThrow(), fd)

    private class Utf8(val segment: MemorySegment, val length: Int)

    private fun Arena.utf8(s: String): Utf8 {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val seg = allocate(bytes.size.toLong().coerceAtLeast(1))
        MemorySegment.copy(bytes, 0, seg, JAVA_BYTE, 0, bytes.size)
        return Utf8(seg, bytes.size)
    }

    /** Looks up the item; returns its SecKeychainItemRef (caller must CFRelease) or NULL. */
    private fun findItem(arena: Arena, name: String, passwordLength: MemorySegment, passwordData: MemorySegment): MemorySegment {
        val service = arena.utf8(CredentialStore.NAMESPACE)
        val account = arena.utf8(name)
        val itemOut = arena.allocate(ADDRESS)
        val status = findGeneric.invoke(
            MemorySegment.NULL, service.length, service.segment, account.length, account.segment,
            passwordLength, passwordData, itemOut,
        ) as Int
        return when (status) {
            ERR_OK -> itemOut.get(ADDRESS, 0)
            ERR_ITEM_NOT_FOUND -> MemorySegment.NULL
            else -> fail("find", name, status)
        }
    }

    override fun put(name: String, secret: String) {
        requireSecretSize(secret)
        Arena.ofConfined().use { arena ->
            val data = arena.utf8(secret)
            try {
                val item = findItem(arena, name, MemorySegment.NULL, MemorySegment.NULL)
                val status = if (item != MemorySegment.NULL) {
                    try {
                        modifyItem.invoke(item, MemorySegment.NULL, data.length, data.segment) as Int
                    } finally {
                        cfRelease.invoke(item)
                    }
                } else {
                    val service = arena.utf8(CredentialStore.NAMESPACE)
                    val account = arena.utf8(name)
                    addGeneric.invoke(
                        MemorySegment.NULL, service.length, service.segment, account.length, account.segment,
                        data.length, data.segment, MemorySegment.NULL,
                    ) as Int
                }
                if (status != ERR_OK) fail("store", name, status)
            } finally {
                data.segment.fill(0)
            }
        }
    }

    override fun get(name: String): String? = Arena.ofConfined().use { arena ->
        val length = arena.allocate(JAVA_INT)
        val dataOut = arena.allocate(ADDRESS)
        val item = findItem(arena, name, length, dataOut)
        if (item == MemorySegment.NULL) return@use null
        cfRelease.invoke(item)
        val size = length.get(JAVA_INT, 0)
        val data = dataOut.get(ADDRESS, 0).reinterpret(size.toLong())
        try {
            val bytes = data.toArray(JAVA_BYTE)
            String(bytes, Charsets.UTF_8).also { bytes.fill(0) }
        } finally {
            data.fill(0)
            freeContent.invoke(MemorySegment.NULL, data)
        }
    }

    override fun delete(name: String): Boolean = Arena.ofConfined().use { arena ->
        val item = findItem(arena, name, MemorySegment.NULL, MemorySegment.NULL)
        if (item == MemorySegment.NULL) return@use false
        try {
            val status = deleteItem.invoke(item) as Int
            if (status != ERR_OK) fail("delete", name, status)
            true
        } finally {
            cfRelease.invoke(item)
        }
    }

    private fun fail(action: String, name: String, status: Int): Nothing {
        if (status in UNAVAILABLE) {
            throw CredentialManagerUnavailableException("Keychain is not usable (OSStatus $status)")
        }
        throw ThurinException("Keychain could not $action '$name' (OSStatus $status)")
    }

    private companion object {
        const val ERR_OK = 0
        const val ERR_ITEM_NOT_FOUND = -25300
        val UNAVAILABLE = setOf(
            -25291, // errSecNotAvailable
            -25294, // errSecNoSuchKeychain
            -25307, // errSecNoDefaultKeychain
            -25308, // errSecInteractionNotAllowed
        )
    }
}
