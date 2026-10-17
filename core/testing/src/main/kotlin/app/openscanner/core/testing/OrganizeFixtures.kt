// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.FolderEntity
import app.openscanner.core.database.TagEntity

/**
 * Rows for the organising tests (M2 2.1): a document, folder or tag with the columns the organising queries read and sensible
 * values for the rest. Shared by every module whose tests seed a [FakeDocumentStore].
 */
fun doc(
    id: String,
    title: String = id,
    folder: String? = null,
    pinned: Boolean = false,
    color: String? = null,
    updatedAt: Long = 1L,
    createdAt: Long = 1L,
    sizeBytes: Long = 0L,
    pageCount: Int = 0,
    docType: String = "document",
    trashedAt: Long? = null,
    isDraft: Boolean = false,
    processingState: String = "IDLE",
): DocumentEntity = DocumentEntity(
    id = id,
    kind = "SCAN",
    title = title,
    docType = docType,
    typeConfidence = null,
    pageCount = pageCount,
    sizeBytes = sizeBytes,
    pinned = pinned,
    color = color,
    sourceMode = "document",
    processingState = processingState,
    createdAt = createdAt,
    updatedAt = updatedAt,
    trashedAt = trashedAt,
    isDraft = isDraft,
    folderId = folder,
)

fun folder(id: String, parent: String? = null, name: String = id): FolderEntity = FolderEntity(
    id = id,
    parentId = parent,
    name = name,
    color = null,
    createdAt = 1L,
    updatedAt = 1L,
)

fun tag(id: String, name: String = id): TagEntity = TagEntity(id = id, name = name, createdAt = 1L)

/** Puts documents, folders and tags into a store, as a migration or an earlier session would have left them. */
suspend fun FakeDocumentStore.seed(
    documents: List<DocumentEntity> = emptyList(),
    folders: List<FolderEntity> = emptyList(),
    tags: List<TagEntity> = emptyList(),
): FakeDocumentStore = apply {
    folders.forEach { this.folders.insert(it) }
    tags.forEach { this.tags.insert(it) }
    documents.forEach { seedDocument(it) }
}
