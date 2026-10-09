// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import java.io.File

/**
 * A directory that appears whole or not at all (M1 1.11-08, FR-PDF-008).
 *
 * A multi-page JPG export is a folder of files. Written straight into its final place, a process killed half-way leaves a
 * folder with some of the pages in it, which the cache would then serve as though it were the export. Here the files are
 * written into a sibling directory and the directory is renamed into place once every one is written and flushed, so the
 * destination is either the previous export or the complete new one - never a partial one.
 */
internal object AtomicDirectory {
    /** The suffixes of the directories this leaves behind if the process dies mid-way; [sweep] removes them. */
    private val LEFTOVERS = listOf(".tmp", ".old")

    /**
     * Runs [fill] against an empty directory and moves the result to [target].
     *
     * @throws ExportException when the directory could not be put in place; whatever was there before is still there.
     */
    fun write(target: File, fill: (File) -> Unit) {
        val parent = target.parentFile ?: throw ExportException("export_write_failed")
        parent.mkdirs()
        val staging = File(parent, target.name + ".tmp")
        val previous = File(parent, target.name + ".old")
        staging.deleteRecursively()
        previous.deleteRecursively()
        if (!staging.mkdirs()) throw ExportException("export_write_failed")
        try {
            fill(staging)
            // The old export is moved aside, not deleted, until the new one is in place: if the rename fails the old one
            // goes back.
            val hadPrevious = target.exists()
            if (hadPrevious && !target.renameTo(previous)) throw ExportException("export_write_failed")
            if (!staging.renameTo(target)) {
                if (hadPrevious) previous.renameTo(target)
                throw ExportException("export_write_failed")
            }
            previous.deleteRecursively()
        } catch (failure: Throwable) {
            staging.deleteRecursively()
            throw failure
        }
    }

    /**
     * Removes what a killed process left beside the exports in [directory].
     *
     * Only entries older than [minimumAgeMs]: an export that is being written right now has a temporary beside it too,
     * and it is not a leftover.
     */
    fun sweep(directory: File, minimumAgeMs: Long = MINIMUM_AGE_MS, now: Long = System.currentTimeMillis()) {
        directory.listFiles()
            ?.filter { entry ->
                LEFTOVERS.any { entry.name.endsWith(it) } && now - entry.lastModified() >= minimumAgeMs
            }
            ?.forEach { it.deleteRecursively() }
    }

    private const val MINIMUM_AGE_MS = 60_000L
}
