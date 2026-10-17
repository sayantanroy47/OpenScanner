// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * A folder in the library's tree (FR-LIB-002).
 *
 * @param parentId the folder this one sits in, or null for a top-level folder.
 * @param documentCount the live documents directly in this folder (not counting subfolders), for the folder tile.
 */
@Serializable
data class Folder(
    val id: FolderId,
    val parentId: FolderId? = null,
    val name: String,
    val color: DocumentColor? = null,
    val documentCount: Int = 0,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** A tag and how many live documents carry it (FR-LIB-002). */
@Serializable
data class Tag(
    val id: TagId,
    val name: String,
    val documentCount: Int = 0,
)

/** What the library's list is ordered by (FR-LIB-003). */
@Serializable
enum class SortKey {
    NAME,
    CREATED,
    MODIFIED,
    SIZE,
    PAGES,
}

/** The library's order: a key and a direction. The default is the most recently changed first. */
@Serializable
data class LibrarySort(
    val key: SortKey = SortKey.MODIFIED,
    val descending: Boolean = true,
)

/**
 * The OCR state of a document, as the filter asks for it (FR-LIB-003). It is read from what the pipeline records: a page
 * has an OCR record once its text has been read, and the document's processing state says whether a read is queued or running.
 *
 * - [DONE]: every page of the document has an OCR record.
 * - [PENDING]: not every page is read, and the pipeline is queued or working on the document now.
 * - [NONE]: not every page is read, and nothing is reading it now. This covers a document whose text recognition failed, or
 *   that this build could not read (no recogniser, or no language for it), which is what the person needs to know.
 */
@Serializable
enum class OcrStatus {
    NONE,
    PENDING,
    DONE,
}

/**
 * What the library lists (FR-LIB-003).
 *
 * Without a tag, colour or type filter the list is the documents directly in [folder] (null is the top level, the documents in
 * no folder). With one, the filters narrow the **whole** library, so a tag found in one folder is found wherever it is; the
 * folder is then ignored. A pinned document is listed in the pinned row, not in the grid, whatever the filter.
 */
@Serializable
data class LibraryFilter(
    val folder: FolderId? = null,
    val tag: TagId? = null,
    val color: DocumentColor? = null,
    val type: DocumentType? = null,
    val ocr: OcrStatus? = null,
) {
    /** True when a tag, colour, type or text state is chosen; the list then covers every folder. */
    val isFiltering: Boolean get() = tag != null || color != null || type != null || ocr != null

    companion object {
        val None = LibraryFilter()
    }
}
