// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId

/** What the system sees of one id: a root, a folder, or a document. */
sealed interface ProviderId {
    data object Root : ProviderId

    data class Folder(val id: FolderId) : ProviderId

    data class Doc(val id: DocumentId) : ProviderId
}

/**
 * The document ids the provider hands the system (M7 7.5, FR-INT-003).
 *
 * A folder and a document share one id space, so each carries a prefix: `folder:<id>` and `doc:<id>`. The root is `root`. An id that
 * matches none of them is not ours, and the provider refuses it.
 */
object ProviderIds {
    const val ROOT = "root"

    /** The MIME type of a PDF, which is the only type a document is offered as. */
    const val MIME_PDF = "application/pdf"

    /** The MIME type the system uses for a folder. */
    const val MIME_DIR = "vnd.android.document/directory"

    private const val FOLDER_PREFIX = "folder:"
    private const val DOC_PREFIX = "doc:"
    private const val MAX_NAME_CHARS = 120
    private const val FALLBACK_NAME = "Document"
    private val unsafeName = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val spaces = Regex("\\s+")

    fun folder(id: FolderId): String = FOLDER_PREFIX + id.value

    fun doc(id: DocumentId): String = DOC_PREFIX + id.value

    /** The id [documentId] names, or null when it is not one this provider made. */
    fun parse(documentId: String): ProviderId? = when {
        documentId == ROOT -> ProviderId.Root

        documentId.startsWith(FOLDER_PREFIX) -> documentId.removePrefix(FOLDER_PREFIX)
            .takeIf { it.isNotEmpty() }
            ?.let { ProviderId.Folder(FolderId(it)) }

        documentId.startsWith(DOC_PREFIX) -> documentId.removePrefix(DOC_PREFIX)
            .takeIf { it.isNotEmpty() }
            ?.let { ProviderId.Doc(DocumentId(it)) }

        else -> null
    }

    /**
     * The file name a document is offered under: its title, with the characters a file system refuses taken out, and `.pdf` added.
     *
     * A title that is empty after cleaning is named `Document`.
     */
    fun pdfName(title: String): String {
        val cleaned = title
            .replace(unsafeName, "_")
            .replace(spaces, " ")
            .trim()
            .trimEnd('.')
            .take(MAX_NAME_CHARS)
            .trim()
        val name = cleaned.ifBlank { FALLBACK_NAME }
        // A title that already ends in .pdf (an imported file's name, kept as the title) is not given a second one.
        return if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"
    }
}

/** One row the provider lists: a folder or a document, as the system's cursor columns need it. */
data class ProviderRow(
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val lastModified: Long,
    /** True when a thumbnail can be drawn for the row. */
    val thumbnail: Boolean,
    /**
     * The size of the PDF the system is given, in bytes, or null when it is not known yet (A10-104). The cursor's size column is then
     * left empty, which the system shows as no size rather than as a wrong one.
     */
    val sizeBytes: Long? = null,
) {
    val isDirectory: Boolean get() = mimeType == ProviderIds.MIME_DIR
}

/** The children of a folder, or of the root, as the provider answers a listing. */
data class ProviderListing(
    val rows: List<ProviderRow>,
    /** True when the app lock is up, so the rows are withheld and the system is told why. */
    val locked: Boolean,
)

/** Row mapping and the lock rule for the provider (M7 7.5, FR-INT-003). Free of Android, so it is tested on the host. */
object ProviderRows {
    fun document(document: Document): ProviderRow = ProviderRow(
        documentId = ProviderIds.doc(document.id),
        displayName = ProviderIds.pdfName(document.title),
        mimeType = ProviderIds.MIME_PDF,
        lastModified = document.updatedAt.toEpochMilliseconds(),
        thumbnail = document.coverThumbPath != null,
        sizeBytes = sizeOf(document),
    )

    /**
     * The size of the file [document] is opened as: the default whole-document PDF, whose length the export records on the document
     * and clears when the content changes (A10-104). An imported PDF is served as its own file, so before its first export its
     * stored size is that file's. A scan never opened through the Files app has no size yet, and none is guessed.
     */
    fun sizeOf(document: Document): Long? =
        document.exportSizeBytes?.takeIf { it > 0 }
            ?: document.sizeBytes.takeIf { document.kind == DocumentKind.PDF && it > 0 }

    fun folder(folder: Folder): ProviderRow = ProviderRow(
        documentId = ProviderIds.folder(folder.id),
        displayName = folder.name,
        mimeType = ProviderIds.MIME_DIR,
        lastModified = folder.updatedAt.toEpochMilliseconds(),
        thumbnail = false,
    )

    /**
     * The listing for a folder while the app lock is [locked]. The rows are read only when the library is open, so a locked library
     * is not read at all, not just not shown.
     */
    fun listing(locked: Boolean, rows: () -> List<ProviderRow>): ProviderListing =
        if (locked) ProviderListing(rows = emptyList(), locked = true) else ProviderListing(rows = rows(), locked = false)
}
