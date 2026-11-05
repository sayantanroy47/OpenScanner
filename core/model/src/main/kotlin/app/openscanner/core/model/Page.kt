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
    /** What the capture-time quality check found wrong with the page, as [QualityFlag] bits (FR-CAP-008). */
    val qualityFlags: Int = 0,
    /** True once the user has said the flagged problem is fine, so the tray stops offering a retake. */
    val qualityDismissed: Boolean = false,
) {
    /** True when the quality check found something and the user has not waved it away. */
    val needsRetake: Boolean get() = qualityFlags != 0 && !qualityDismissed

    /** True when the page's outline should be looked at before it is trusted, and the user has not said it is fine. */
    val cropDoubtful: Boolean get() = qualityFlags and QualityFlag.CROP_DOUBTFUL != 0 && !qualityDismissed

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

    /** A passport or travel document, whose machine-readable zone is read into fields (FR-CAP-020). */
    PASSPORT("passport"),

    /** A photograph or print, scanned for the picture and not for text (FR-CAP-022). */
    PHOTO("photo"),

    /** A table, read into rows and columns that can be corrected and exported as a spreadsheet (FR-OCR-007). */
    TABLE("table"),

    /** Pages kept as evidence: the originals are signed when the scan is finished (FR-SEC-005). */
    EVIDENCE("evidence"),
    ;

    companion object {
        fun fromId(id: String): DocumentType = entries.firstOrNull { it.id == id } ?: UNKNOWN
    }
}

/**
 * The problems a captured page can have, as bits of [Page.qualityFlags] (FR-CAP-008).
 *
 * Bits rather than an enum column so a page can carry several at once and the database stays one integer wide;
 * the values are persisted, so a bit is never reused for a different meaning.
 */
object QualityFlag {
    /** The page is out of focus or smeared by movement. */
    const val BLURRY: Int = 1

    /** A bright reflection covers part of the page. */
    const val GLARE: Int = 2

    /** The page runs off the edge of the picture. */
    const val CUT_OFF: Int = 4

    /** The outline found in an imported picture is probably not the page: a wrong object, a second sheet, a page half missed. */
    const val CROP_DOUBTFUL: Int = 8

    fun names(flags: Int): List<String> = buildList {
        if (flags and BLURRY != 0) add("blurry")
        if (flags and GLARE != 0) add("glare")
        if (flags and CUT_OFF != 0) add("cut_off")
        if (flags and CROP_DOUBTFUL != 0) add("crop_doubtful")
    }
}
