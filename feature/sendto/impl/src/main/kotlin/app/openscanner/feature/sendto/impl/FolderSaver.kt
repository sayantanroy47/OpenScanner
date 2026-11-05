// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import app.openscanner.core.domain.export.ExportArtifact
import kotlinx.coroutines.CancellationException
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

    /**
     * Removes every file [create] made, after a save that did not finish. A save that stops part way would otherwise leave some of
     * the person's pages in the folder with no sign that the rest are missing.
     */
    fun discardCreated() = Unit

    /**
     * Gives every file [create] made its name, once the save has written all of them. A sink that wrote under a temporary name, so a save
     * killed part way never shows a truncated file under the person's name, renames them here. A sink that wrote under the name already does
     * nothing. Returns false when a file could not be given its name: the save then counts as failed, not as done.
     */
    fun commit(): Boolean = true
}

/** Saves an export into a [FolderSink]. */
object FolderSaver {
    /**
     * Writes every file of [artifact] into [sink] and returns how many were written, or null when one could not be.
     *
     * A single file (a PDF, a ZIP, a text file, a long image) is one file. A JPG or PNG export is a **folder** of one image per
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
        return try {
            files.forEach { file ->
                val name = if (source.isDirectory) file.name else artifact.displayName
                val output = sink.create(name, mimeFor(artifact, file)) ?: error("no output for $name")
                output.use { out -> file.inputStream().use { it.copyTo(out) } }
            }
            if (!sink.commit()) {
                sink.discardCreated()
                return null
            }
            files.size
        } catch (cancelled: CancellationException) {
            sink.discardCreated()
            throw cancelled
        } catch (failed: Exception) {
            sink.discardCreated()
            null
        }
    }

    private fun mimeFor(artifact: ExportArtifact, file: File): String =
        if (File(artifact.path).isDirectory && artifact.format.isImage) {
            // Each page is a picture of the format's own type: a JPEG for JPG, a PNG for PNG (A10a-011).
            artifact.format.mimeType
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

    /** The documents this sink made and has not yet named, with the name each is to have. */
    private val made = mutableListOf<Pair<Uri, String>>()

    /**
     * The documents [commit] has already named. A save that fails after some files were named must take them back out as well, or the
     * person is told the save failed while the pages that were named stay in the folder (A10a-003).
     */
    private val named = mutableListOf<Uri>()

    /** Each file is written under a hidden temporary name, and [commit] gives it its own name once the save is whole. */
    override fun create(name: String, mimeType: String): OutputStream? {
        val document = DocumentsContract.createDocument(resolver, parent, mimeType, ".$name.partial") ?: return null
        made += document to name
        return resolver.openOutputStream(document)
    }

    /** Gives each file its name. False when one could not be named, which leaves that file under its temporary name. */
    override fun commit(): Boolean {
        var allNamed = true
        val pending = made.toList()
        pending.forEach { (document, name) ->
            val renamed = renameFree(document, name)
            if (renamed != null) {
                made.remove(document to name)
                named += renamed
            } else {
                allNamed = false
            }
        }
        return allNamed
    }

    /** Removes every file this save made, under its temporary name or its own: a save that did not finish leaves none of them behind. */
    override fun discardCreated() {
        made.forEach { (document, _) -> runCatching { DocumentsContract.deleteDocument(resolver, document) } }
        named.forEach { document -> runCatching { DocumentsContract.deleteDocument(resolver, document) } }
        made.clear()
        named.clear()
    }

    /**
     * Gives [document] [name], or the first "name (n).ext" the provider accepts: a provider refuses a rename onto a name already taken, so a
     * clash is numbered as the provider would have numbered the file. Returns the file's new address, or null when no name was taken.
     */
    private fun renameFree(document: Uri, name: String): Uri? {
        val stem = name.substringBeforeLast('.', name)
        val extension = name.substring(stem.length)
        for (number in 1..MAX_CLASH_NUMBER) {
            val candidate = if (number == 1) name else "$stem ($number)$extension"
            val renamed = runCatching { DocumentsContract.renameDocument(resolver, document, candidate) }.getOrNull()
            if (renamed != null) return renamed
        }
        return null
    }

    private companion object {
        const val MAX_CLASH_NUMBER = 99
    }
}
