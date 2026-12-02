package com.jitunicornfx.thurin.launch

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT

/**
 * Puts thurin into a Windows Job Object with KILL_ON_JOB_CLOSE. Children inherit the job, so if
 * thurin is hard-killed (TerminateProcess, which skips shutdown hooks) the server dies with it.
 */
object WindowsJobObject {
    private const val JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9
    private const val JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000
    private const val EXTENDED_LIMIT_INFO_SIZE = 144L // JOBOBJECT_EXTENDED_LIMIT_INFORMATION on 64-bit
    private const val LIMIT_FLAGS_OFFSET = 16L

    /** Kept open for the life of the process; closing it (on exit) kills the job. */
    @Volatile
    private var job: MemorySegment? = null

    /** Best effort: failures are ignored and the shutdown hook remains the fallback. */
    @Synchronized
    fun killChildrenWhenThisProcessExits(): Boolean {
        if (job != null) return true
        return try {
            val linker = Linker.nativeLinker()
            val kernel32 = SymbolLookup.libraryLookup("Kernel32", Arena.global())
            val create = linker.downcallHandle(kernel32.find("CreateJobObjectW").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS))
            val setInfo = linker.downcallHandle(
                kernel32.find("SetInformationJobObject").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT),
            )
            val assign = linker.downcallHandle(kernel32.find("AssignProcessToJobObject").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
            val current = linker.downcallHandle(kernel32.find("GetCurrentProcess").orElseThrow(), FunctionDescriptor.of(ADDRESS))

            val handle = create.invoke(MemorySegment.NULL, MemorySegment.NULL) as MemorySegment
            if (handle == MemorySegment.NULL) return false
            Arena.ofConfined().use { arena ->
                val info = arena.allocate(EXTENDED_LIMIT_INFO_SIZE, 8)
                info.set(JAVA_INT, LIMIT_FLAGS_OFFSET, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE)
                val ok = setInfo.invoke(handle, JOB_OBJECT_EXTENDED_LIMIT_INFORMATION, info, EXTENDED_LIMIT_INFO_SIZE.toInt()) as Int
                if (ok == 0) return false
            }
            val self = current.invoke() as MemorySegment
            if ((assign.invoke(handle, self) as Int) == 0) return false
            job = handle
            true
        } catch (_: Throwable) {
            false
        }
    }
}
