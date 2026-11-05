// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * The two document kinds (ARD §7.1, ADR-0004).
 *
 * v1.0 produces [SCAN] documents only; [PDF] arrives with the PDF toolkit (v1.1+).
 */
@Serializable
enum class DocumentKind {
    SCAN,
    PDF,
}

/**
 * Where a document's pages came from. Drives the default filter, the default document type and
 * which capture-mode post-processing applies (ADR-0014).
 */
@Serializable
enum class SourceMode(val id: String) {
    DOCUMENT("document"),
    ID_CARD("idcard"),
    BOOK("book"),
    WHITEBOARD("whiteboard"),
    RECEIPT("receipt"),
    BARCODE("barcode"),
    BUSINESS_CARD("businesscard"),
    PASSPORT("passport"),

    /** Text grab reads a picture and keeps nothing, so no stored document has this mode; the camera still needs an id. */
    TEXT_GRAB("textgrab"),

    /** Several shots of one glossy print, combined into one page without glare (M1 1.20-01). */
    PHOTO("photo"),

    /** A table photographed to become a spreadsheet (M1 1.22-02). */
    TABLE("table"),

    /** Pages that can later prove they were taken here, then, and unchanged (M1 1.23-02). */
    EVIDENCE("evidence"),

    /** A picture of a person taken to become a passport or visa photograph (M1 1.20-02). */
    ID_PHOTO("idphoto"),

    /** Overlapping pieces of something too long for one frame (a till roll), joined into one tall page (M1 1.18-02). */
    LONG("long"),

    /**
     * Pages that were not captured here: a photograph from the gallery, a file from the Files app, a PDF opened as a scan
     * (M1 1.12). Stored as text like the others, so adding it needs no schema change and an older build reads it as
     * `document`.
     */
    IMPORT("import"),
    ;

    companion object {
        fun fromId(id: String): SourceMode = entries.firstOrNull { it.id == id } ?: DOCUMENT
    }
}

/** The per-document pipeline state shown as a status badge (FR-LIB-008, ARD §9). */
@Serializable
enum class ProcessingState {
    /** Nothing queued, nothing running. */
    IDLE,

    /** A render/OCR/index step is queued behind another document. */
    QUEUED,

    /** A step is running now. */
    PROCESSING,

    /** Every step this build knows about has run against the current input hash. */
    DONE,

    /** A step failed and can be retried (FR-LIB-008). */
    FAILED,
    ;

    val isBusy: Boolean get() = this == QUEUED || this == PROCESSING
}

/**
 * A document as the UI sees it: everything the library and document screens need, without page
 * bodies (ARD §7.2 `DOCUMENT`).
 *
 * @param id stable identifier; also the storage folder name (ARD §7.3).
 * @param pageCount denormalised so the library does not have to count rows.
 * @param sizeBytes total of the originals plus any kept renders.
 */
@Serializable
data class Document(
    val id: DocumentId,
    val kind: DocumentKind = DocumentKind.SCAN,
    val title: String,
    val docType: DocumentType = DocumentType.UNKNOWN,
    val typeConfidence: Float? = null,
    val pageCount: Int = 0,
    val sizeBytes: Long = 0,
    val pinned: Boolean = false,
    val color: DocumentColor? = null,
    val sourceMode: SourceMode = SourceMode.DOCUMENT,
    val processingState: ProcessingState = ProcessingState.IDLE,
    val createdAt: Instant,
    val updatedAt: Instant,
    /** When the document entered the trash; null while it is live (FR-LIB-006). */
    val trashedAt: Instant? = null,
    /** The first page's thumbnail file, or null until one has been made; the library card draws it. */
    val coverThumbPath: String? = null,
    /** The archive serial number from an `ASN` label on the paper, when one was read (M1 1.16-03). */
    val asn: Long? = null,
    /** The first other code read on the document's pages, for `{barcode}` in a file name (M1 1.16-03). */
    val barcode: String? = null,
    /**
     * True once the person has named the document, or it was named from its file: automatic naming (FR-AI-003) never renames
     * it again. False while the title is the default the app gave it, and the pipeline may name it (M1 2.3-04).
     */
    val titleLocked: Boolean = false,
    /** The folder the document sits in, or null for the top level (FR-LIB-002). */
    val folder: FolderId? = null,
    /**
     * A card the person has marked sensitive (FR-LIB-016, schema 12). The shelf opens it only after the app lock has been
     * passed again, so a card on a shared screen is not read at a glance.
     */
    val sensitive: Boolean = false,
    /** The `Symbology` name the reader reported for [barcode], or null when it did not say (schema 21, FR-LIB-016). */
    val barcodeFormat: String? = null,
    /**
     * The first non-empty line of the recognised text, trimmed to 48 characters, or null while no text has been read (schema 27).
     * The library shows it under the title, so a document is recognised without opening it. Hidden on sensitive documents.
     */
    val firstLine: String? = null,
    /**
     * The label of the app a document was shared into OpenScanner from, or null for a document made here (schema 27). The
     * library shows the day and time instead of a name the person never saw.
     */
    val sourceApp: String? = null,
    /**
     * For a PDF made from a scan so the PDF tools can work on it (A14-007, schema 29): the scan it was made from. Null for every other
     * document, and again once that scan is deleted for good. The PDF tools reuse this copy rather than making a new one per tap.
     */
    val pdfCopyOf: DocumentId? = null,
    /**
     * The size in bytes of the document's last built export (A10-104, schema 29), or null when none was built since its content last
     * changed. The Files app shows it as the document's size.
     */
    val exportSizeBytes: Long? = null,
) {
    val isTrashed: Boolean get() = trashedAt != null

    /** Trash retention is 30 days (FR-LIB-006). */
    fun purgeAt(retention: kotlin.time.Duration = TRASH_RETENTION): Instant? =
        trashedAt?.plus(retention)

    companion object {
        val TRASH_RETENTION: kotlin.time.Duration = kotlin.time.Duration.parse("30d")
    }
}

/** Icon-only colour label. Folders and tags are v1.1; colour is a v1.0 library affordance. */
@Serializable
enum class DocumentColor {
    SAFFRON,
    CLAY,
    SAGE,
    SLATE,
    PLUM,
}
