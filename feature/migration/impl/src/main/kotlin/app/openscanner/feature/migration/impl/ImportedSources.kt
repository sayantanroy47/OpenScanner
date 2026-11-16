// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import java.io.File
import java.security.MessageDigest

/**
 * The source files this library has already imported, by fingerprint (R12b-013, R12c-005), so a second import of the same folder or
 * ZIP does not make every document again.
 *
 * A fingerprint names one source file: for a folder, the provider's document and its size and time; for a ZIP, the entry's path in
 * the archive and its size and time (the extracted copy's own path changes with every look). One fingerprint per line in a small
 * file of the app's own, hashed so the file stays small and holds no folder names. A finished item adds its files' fingerprints; a
 * file the importer could not read is not added, so it is offered again.
 *
 * The record is a hint, not a lock: a document the person deleted since is still recorded, which is why the summary offers
 * "Import these again" ([MigrationImportAction.IncludeImported]) whenever it leaves files out.
 */
class ImportedSources(private val dir: File) {
    private val file: File get() = File(dir, FILE)

    /** Every recorded fingerprint. Empty when nothing was imported yet or the record cannot be read. */
    @Synchronized
    fun all(): Set<String> {
        val source = file
        if (!source.isFile) return emptySet()
        return runCatching { source.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() }.toHashSet() }
            .getOrDefault(emptySet())
    }

    /** Adds [fingerprints] that are not recorded yet. A write that fails is not the import's failure: the file is only a hint. */
    @Synchronized
    fun record(fingerprints: Collection<String>) {
        if (fingerprints.isEmpty()) return
        val known = all()
        val fresh = fingerprints.filter { it.isNotBlank() && it !in known }.distinct()
        if (fresh.isEmpty()) return
        runCatching {
            dir.mkdirs()
            java.io.FileOutputStream(file, true).use { output ->
                output.write(fresh.joinToString(separator = "\n", postfix = "\n").toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
        }
    }

    companion object {
        /** The folder under the app's files the record lives in. Not under `migration/`, whose job folders are swept. */
        const val DIR = "migration-imported"
        private const val FILE = "fingerprints.txt"

        /** The fingerprint of a file from a folder: [document] is the provider's document id, independent of the folder picked. */
        fun ofDocument(authority: String, document: String, sizeBytes: Long, modifiedMillis: Long): String =
            hash("doc|$authority|$document|$sizeBytes|$modifiedMillis")

        /** The fingerprint of a ZIP entry: its path in the archive, its size and the time the archive records for it. */
        fun ofZipEntry(path: String, sizeBytes: Long, modifiedMillis: Long): String =
            hash("zip|$path|$sizeBytes|$modifiedMillis")

        private fun hash(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .take(HASH_BYTES).joinToString("") { "%02x".format(it) }

        private const val HASH_BYTES = 16
    }
}

/** A plan with the files already imported left out, and how many were left out. */
data class NewFiles(val plan: MigrationPlan, val alreadyImported: Int)

/**
 * Leaves out of [plan] every file whose fingerprint is in [known] (R12b-013). The grouping is the full source's, so a scan whose
 * pages were all imported before drops out whole, and a scan with new pages keeps only those. A file with no fingerprint is kept.
 */
fun MigrationPlan.withoutImported(known: Set<String>): NewFiles {
    if (known.isEmpty()) return NewFiles(this, 0)
    var left = 0
    val kept = items.mapNotNull { item ->
        val files = item.files.filter { file -> file.fingerprint == null || file.fingerprint !in known }
        left += item.files.size - files.size
        if (files.isEmpty())
            null
        else if (files.size == item.files.size)
            item
        else
            item.copy(files = files)
    }
    return NewFiles(copy(items = kept), left)
}
