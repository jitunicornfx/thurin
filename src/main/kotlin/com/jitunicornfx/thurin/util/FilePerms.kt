package com.jitunicornfx.thurin.util

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/** Helpers that keep files which may contain secrets readable by their owner only. */
object FilePerms {
    private fun posixView(path: Path): PosixFileAttributeView? =
        Files.getFileAttributeView(path, PosixFileAttributeView::class.java)

    /** Creates [dir] (and parents) and restricts it to the owner. */
    fun ensureOwnerOnlyDirectory(dir: Path) {
        Files.createDirectories(dir)
        restrictToOwner(dir, directory = true)
    }

    /** Creates a new empty file that only its owner can read or write. Fails if the file exists. */
    fun createOwnerOnlyFile(file: Path): Path {
        if (posixView(file.parent) != null) {
            Files.createFile(
                file,
                PosixFilePermissions.asFileAttribute(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)),
            )
        } else {
            Files.createFile(file)
        }
        restrictToOwner(file, directory = false)
        return file
    }

    fun restrictToOwner(path: Path, directory: Boolean) {
        val posix = posixView(path)
        if (posix != null) {
            val perms = mutableSetOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            if (directory) perms += PosixFilePermission.OWNER_EXECUTE
            posix.setPermissions(perms)
            return
        }
        val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
        val entry = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(acl.owner)
            .setPermissions(AclEntryPermission.entries.toSet())
            .apply { if (directory) setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT) }
            .build()
        // Replaces the whole DACL, so only the owner keeps access.
        acl.acl = listOf(entry)
    }

    /** True when nobody but the owner is granted access to [path]. */
    fun isOwnerOnly(path: Path): Boolean {
        val posix = posixView(path)
        if (posix != null) {
            return posix.readAttributes().permissions()
                .none { it.name.startsWith("GROUP_") || it.name.startsWith("OTHERS_") }
        }
        val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return false
        val owner = acl.owner
        return acl.acl.filter { it.type() == AclEntryType.ALLOW }.all { it.principal() == owner }
    }

    /** Copies the permissions of [from] onto [to], best effort. */
    fun copyPermissions(from: Path, to: Path) {
        try {
            val srcPosix = posixView(from)
            if (srcPosix != null) {
                posixView(to)?.setPermissions(srcPosix.readAttributes().permissions())
                return
            }
            val srcAcl = Files.getFileAttributeView(from, AclFileAttributeView::class.java) ?: return
            Files.getFileAttributeView(to, AclFileAttributeView::class.java)?.acl = srcAcl.acl
        } catch (_: Exception) {
            // Keep the permissions inherited from the directory.
        }
    }
}
