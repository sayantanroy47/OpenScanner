// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import app.openscanner.core.domain.export.ExportArtifact
import java.io.File
import java.io.OutputStream

/**
 * Somewhere a file can be created by name: a folder the person chose (M1 1.11-10).
 *
 * An interface so what is saved can be tested without a document provider: the real one is a Storage Access Framework tree
 * ([SafFolderSink]), and the test's is a directory.
 */
interface FolderSink {
    /** A new, writable file called [name]; the provider renames it if the name is taken, and says what it chose. */
    fun create(name: String, mimeType: String): OutputStream?
}

/** Saves an export into a [FolderSink]. */
object FolderSaver {
    /**
     * Writes every file of [artifact] into [sink] and returns how many were written, or null when one could not be.
     *
     * A single file (a PDF, a ZIP, a text file, a long image) is one file. A JPG export is a **folder** of one image per
     * page, and every page is written - the first page standing in for the lot was what saving did before this.
     */
    fun save(artifact: ExportArtifact, sink: FolderSink): Int? {
        val source = File(artifact.path)
        val files = if (source.isDirectory) {
            source.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        } else {
            listOf(source)
        }
        if (files.isEmpty()) return null
        return runCatching {
            files.forEach { file ->
                val name = if (source.isDirectory) file.name else artifact.displayName
                val output = sink.create(name, mimeFor(artifact, file)) ?: error("no output for $name")
                output.use { out -> file.inputStream().use { it.copyTo(out) } }
            }
            files.size
        }.getOrNull()
    }

    private fun mimeFor(artifact: ExportArtifact, file: File): String =
        if (File(artifact.path).isDirectory && artifact.format.isImage) {
            "image/jpeg"
        } else {
            artifact.mimeType.ifBlank { file.extension }
        }
}

/** A folder the person picked through the system's folder picker, written to through the document provider. */
class SafFolderSink(
    private val resolver: ContentResolver,
    treeUri: Uri,
) : FolderSink {
    private val parent: Uri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri),
    )

    override fun create(name: String, mimeType: String): OutputStream? {
        val created = DocumentsContract.createDocument(resolver, parent, mimeType, name) ?: return null
        return resolver.openOutputStream(created)
    }
}
