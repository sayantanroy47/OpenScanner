// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable

/**
 * A page of a scan document (ARD §7.2 `PAGE`).
 *
 * @param originalPath immutable capture, relative to the document folder. Never rewritten.
 * @param recipe the edit recipe; the original plus the recipe is the page (FR-EDT-007).
 * @param engineVersion the render-engine version the cached [renderPath] was produced with. Part of
 *   the cache key, so bumping a filter algorithm invalidates renders lazily (ARD §7.4).
 * @param width pixel width of the rendered page, not of the original.
 */
@Serializable
data class Page(
    val id: PageId,
    val documentId: DocumentId,
    val index: Int,
    val originalPath: String,
    val recipe: Recipe = Recipe(),
    val engineVersion: String,
    val renderPath: String? = null,
    val thumbPath: String? = null,
    val width: Int = 0,
    val height: Int = 0,
) {
    /** The cache key of the current render (ARD §7.4). */
    val renderRevision: String get() = "${recipe.contentHash()}:$engineVersion"
}

/** What a page is, used for naming, the details sheet and (later) routing. */
@Serializable
enum class DocumentType(val id: String) {
    UNKNOWN("unknown"),
    DOCUMENT("document"),
    RECEIPT("receipt"),
    ID_CARD("id_card"),
    BOOK("book"),
    WHITEBOARD("whiteboard"),
    BUSINESS_CARD("business_card"),
    /** A label whose subject is the code on it rather than a page (FR-CAP-019). */
    BARCODE("barcode"),
    ;

    companion object {
        fun fromId(id: String): DocumentType = entries.firstOrNull { it.id == id } ?: UNKNOWN
    }
}
