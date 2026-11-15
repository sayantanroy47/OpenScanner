// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.PageLayout

/**
 * A picture a figure refers to: its encoded bytes ([png] is the name the bytes have always had) and the size they were drawn at, in
 * pixels. [jpeg] is true when the bytes are a JPEG: a photograph cut from a scan is a fifth of the size as a JPEG, and the writers then
 * name and type it as one.
 */
class OfficePicture(val png: ByteArray, val widthPx: Int, val heightPx: Int, val jpeg: Boolean = false) {
    init {
        require(widthPx > 0 && heightPx > 0) { "A picture has a size" }
    }

    /** The file extension of the bytes: `jpg` or `png`. */
    val extension: String get() = if (jpeg) "jpg" else "png"

    /** The media type of the bytes. */
    val mimeType: String get() = if (jpeg) "image/jpeg" else "image/png"
}

/**
 * One page of the output (M5 5.3): its size in points, its analysed layout, and the pictures of its figures.
 *
 * [pictures] is keyed by the index of a figure block in [layout]'s blocks. A figure with no entry is written without its picture,
 * but its place is kept, so a reader still sees that something sat there.
 */
class OfficePage(
    val index: Int,
    val widthPt: Float,
    val heightPt: Float,
    val layout: PageLayout,
    val pictures: Map<Int, OfficePicture> = emptyMap(),
) {
    init {
        require(widthPt > 0f && heightPt > 0f) { "A page has a size" }
    }

    /** The blocks a written document shows: headers and footers were found and are left out, as a reflow leaves them out. */
    val contentBlocks: List<Pair<Int, LayoutBlock>>
        get() = layout.blocks.withIndex()
            .filter { it.value.kind != BlockKind.HEADER && it.value.kind != BlockKind.FOOTER }
            .map { it.index to it.value }
}

/**
 * A document to write (M5 5.3). The pages are in order, each with the layout the analyser gave it.
 *
 * [created] is an ISO-8601 instant (`2026-10-17T10:00:00Z`), written into the metadata of every format; the writers never read the
 * clock, so the same input gives the same bytes.
 */
class OfficeDocument(
    val title: String,
    val pages: List<OfficePage>,
    val created: String,
    /** A BCP 47 language tag, or [UNDETERMINED_LANGUAGE] when the language is not known. */
    val language: String = UNDETERMINED_LANGUAGE,
    /** Where the document came from. The Markdown frontmatter names it. */
    val source: String = "OpenScanner",
    /** The tags the person gave the document. Empty when there are none. */
    val tags: List<String> = emptyList(),
) {
    init {
        require(pages.isNotEmpty()) { "A document has at least one page" }
    }

    companion object {
        const val UNDETERMINED_LANGUAGE = "und"
    }
}

/** One file an export produced: its name in the output folder, its media type and its bytes. */
class OfficeFile(val name: String, val mimeType: String, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is OfficeFile && name == other.name && mimeType == other.mimeType && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = (name.hashCode() * 31 + mimeType.hashCode()) * 31 + bytes.contentHashCode()
}
