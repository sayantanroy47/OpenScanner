// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The form designer's working copy of one PDF, kept beside it (R11b-012).
 *
 * The designer edits the copy, not the file, and the session keeps its unsaved changes in the copy from time to time and when the app
 * leaves the screen. A process that is killed with fields placed but not saved therefore leaves them in the copy, and the next open of
 * the designer picks the copy up again. Save puts the copy over the file; leaving without saving removes it.
 *
 * The copy belongs to one version of the file: [stamp] records a digest of the file's bytes it was made from. A copy whose file has
 * changed since (another tool wrote it) describes an older file, and putting it back would undo that write, so it is dropped instead.
 * The bytes decide, not the file's size and time stamp: a time stamp that moved without the bytes changing (a copy, a sync, a backup
 * restore) must not throw away the fields the person placed (DT2-028).
 * The copy is the file's bytes plus the designer's changes, so a password-protected file's copy is protected by the same password.
 */
internal class FormDesignDraft(val file: File) {
    /** The working copy the designer opens. */
    val copy: File = File(file.parentFile, "${file.name}.design-draft")

    /** The record of the file version the copy was made from. */
    private val stamp: File = File(file.parentFile, "${file.name}.design-draft.stamp")

    /** What [prepare] found. */
    enum class Start {
        /** No earlier copy: a fresh one was made from the file. */
        FRESH,

        /** An earlier copy of this version of the file was found: the designer reopens it with its unsaved changes. */
        RESTORED,

        /** An earlier copy was found, but the file has changed since it was made, so it was dropped and a fresh one made. */
        DROPPED,
    }

    /** Makes the working copy, or keeps an earlier one that still belongs to the file. Throws [IOException] when no copy can be made. */
    fun prepare(): Start {
        if (copy.isFile && copy.length() > 0 && recorded() == fingerprintOf(file)) return Start.RESTORED
        val hadOne = copy.exists()
        fresh()
        return if (hadOne) Start.DROPPED else Start.FRESH
    }

    /** Throws the earlier copy away and makes a fresh one from the file, as when the earlier copy cannot be opened. */
    fun fresh() {
        val staged = File(copy.parentFile, "${copy.name}.tmp")
        try {
            Files.copy(file.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
            sync(staged)
            Files.move(staged.toPath(), copy.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
        record()
    }

    /**
     * Puts the copy over the file: copied beside it, flushed, and renamed over it, so the file is whole whatever happens. The copy is
     * then the file's own version again.
     */
    fun publish() {
        sync(copy)
        val staged = File(file.parentFile, "${file.name}.design-save.tmp")
        try {
            Files.copy(copy.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
            sync(staged)
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
        record()
    }

    /** Removes the copy and its record: the designer was left without saving, or nothing was changed. */
    fun discard() {
        copy.delete()
        stamp.delete()
        File(copy.parentFile, "${copy.name}.tmp").delete()
    }

    private fun record() {
        try {
            stamp.writeText(fingerprintOf(file), Charsets.UTF_8)
        } catch (error: IOException) {
            // Without a record the copy is not restored later; it is still used for this session.
            stamp.delete()
        }
    }

    private fun recorded(): String? = stamp.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8).trim() }.getOrNull() }

    /** A SHA-256 digest of [target]'s bytes, read in full: the version the copy was made from. Throws [IOException] when it cannot be read. */
    private fun fingerprintOf(target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sync(target: File) {
        RandomAccessFile(target, "rw").use { it.fd.sync() }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
