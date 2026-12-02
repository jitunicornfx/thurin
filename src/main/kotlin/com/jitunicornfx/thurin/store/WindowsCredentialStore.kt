package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.ThurinException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.lang.invoke.VarHandle

/**
 * Windows Credential Manager through advapi32 `CredWriteW` / `CredReadW` / `CredDeleteW`,
 * called with the Java FFM API. Items are generic credentials with target `thurin:<name>`.
 */
class WindowsCredentialStore : CredentialStore {
    override val description = "Windows Credential Manager"

    private val linker = Linker.nativeLinker()
    private val advapi = SymbolLookup.libraryLookup("Advapi32", Arena.global())
    private val captureLastError = Linker.Option.captureCallState("GetLastError")
    private val lastError: VarHandle = Linker.Option.captureStateLayout()
        .varHandle(MemoryLayout.PathElement.groupElement("GetLastError"))

    private val credWrite = downcall("CredWriteW", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))
    private val credRead = downcall("CredReadW", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS))
    private val credDelete = downcall("CredDeleteW", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT))
    private val credFree: MethodHandle = linker.downcallHandle(
        advapi.find("CredFree").orElseThrow(),
        FunctionDescriptor.ofVoid(ADDRESS),
    )

    private fun downcall(name: String, fd: FunctionDescriptor): MethodHandle =
        linker.downcallHandle(advapi.find(name).orElseThrow(), fd, captureLastError)

    private fun target(name: String) = "${CredentialStore.NAMESPACE}:$name"

    private fun Arena.wide(s: String): MemorySegment = allocateFrom(s, Charsets.UTF_16LE)

    private fun Arena.captureState(): MemorySegment = allocate(Linker.Option.captureStateLayout())

    private fun errorOf(state: MemorySegment): Int = lastError.get(state, 0L) as Int

    override fun put(name: String, secret: String) {
        requireSecretSize(secret)
        val bytes = secret.toByteArray(Charsets.UTF_8)
        Arena.ofConfined().use { arena ->
            val blob = arena.allocate(bytes.size.toLong())
            MemorySegment.copy(bytes, 0, blob, JAVA_BYTE, 0, bytes.size)
            bytes.fill(0)
            val cred = arena.allocate(CRED_SIZE, 8) // zero-filled
            cred.set(JAVA_INT, OFF_TYPE, CRED_TYPE_GENERIC)
            cred.set(ADDRESS, OFF_TARGET_NAME, arena.wide(target(name)))
            cred.set(ADDRESS, OFF_COMMENT, arena.wide("Managed by thurin"))
            cred.set(JAVA_INT, OFF_BLOB_SIZE, blob.byteSize().toInt())
            cred.set(ADDRESS, OFF_BLOB, blob)
            cred.set(JAVA_INT, OFF_PERSIST, CRED_PERSIST_LOCAL_MACHINE)
            cred.set(ADDRESS, OFF_USER_NAME, arena.wide(name))
            val state = arena.captureState()
            val ok = credWrite.invoke(state, cred, 0) as Int
            blob.fill(0)
            if (ok == 0) throw ThurinException("CredWriteW failed for '$name' (Windows error ${errorOf(state)})")
        }
    }

    override fun get(name: String): String? = Arena.ofConfined().use { arena ->
        val out = arena.allocate(ADDRESS)
        val state = arena.captureState()
        val ok = credRead.invoke(state, arena.wide(target(name)), CRED_TYPE_GENERIC, 0, out) as Int
        if (ok == 0) {
            val err = errorOf(state)
            if (err == ERROR_NOT_FOUND) return@use null
            throw ThurinException("CredReadW failed for '$name' (Windows error $err)")
        }
        val cred = out.get(ADDRESS, 0).reinterpret(CRED_SIZE)
        try {
            val size = cred.get(JAVA_INT, OFF_BLOB_SIZE)
            val blob = cred.get(ADDRESS, OFF_BLOB).reinterpret(size.toLong())
            val bytes = blob.toArray(JAVA_BYTE)
            String(bytes, Charsets.UTF_8).also { bytes.fill(0) }
        } finally {
            credFree.invoke(cred)
        }
    }

    override fun delete(name: String): Boolean = Arena.ofConfined().use { arena ->
        val state = arena.captureState()
        val ok = credDelete.invoke(state, arena.wide(target(name)), CRED_TYPE_GENERIC, 0) as Int
        if (ok != 0) return@use true
        val err = errorOf(state)
        if (err == ERROR_NOT_FOUND) false else throw ThurinException("CredDeleteW failed for '$name' (Windows error $err)")
    }

    private companion object {
        // CREDENTIALW layout on 64-bit Windows (x64 and arm64).
        const val CRED_SIZE = 80L
        const val OFF_TYPE = 4L
        const val OFF_TARGET_NAME = 8L
        const val OFF_COMMENT = 16L
        const val OFF_BLOB_SIZE = 32L
        const val OFF_BLOB = 40L
        const val OFF_PERSIST = 48L
        const val OFF_USER_NAME = 72L

        const val CRED_TYPE_GENERIC = 1
        const val CRED_PERSIST_LOCAL_MACHINE = 2
        const val ERROR_NOT_FOUND = 1168
    }
}
