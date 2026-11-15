// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * A file that appears whole or not at all (ARD 7.5, A14-012).
 *
 * What [write] puts into a scratch file beside the target is flushed to storage and then renamed over the target. The scratch file
 * has a name of its own, so two writes of one target do not share it, and it is removed when the write fails: a partial file left in
 * the export folder would otherwise be served as an export, and would fill the space the next one needs. The name ends in `.tmp`,
 * which is what [AtomicDirectory.sweep] looks for after a process was killed.
 */
internal object AtomicFile {
    /** Runs [fill] against a scratch file, then commits it as [target]. The target is untouched when [fill] or the commit fails. */
    suspend fun write(target: File, fill: suspend (File) -> Unit) {
        val parent = target.parentFile ?: throw ExportException("export_write_failed")
        parent.mkdirs()
        val temp = File(parent, "${target.name}.${UUID.randomUUID().toString().take(UNIQUE_CHARS)}.tmp")
        var committed = false
        try {
            fill(temp)
            commit(temp, target)
            committed = true
        } finally {
            if (!committed) temp.delete()
        }
    }

    /** Writes [bytes] to [target] as [write] does, flushed before the commit. */
    suspend fun writeBytes(target: File, bytes: ByteArray) = write(target) { temp ->
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    /** Renames [temp] over [target]. A target the rename cannot replace is removed first, as the other writers of the app do. */
    private fun commit(temp: File, target: File) {
        if (temp.renameTo(target)) return
        // Recursively: a CSV of several tables was a folder at the same path, and a folder with files in it cannot be deleted whole.
        target.deleteRecursively()
        if (!temp.renameTo(target)) throw ExportException("export_write_failed")
    }

    private const val UNIQUE_CHARS = 8
}
