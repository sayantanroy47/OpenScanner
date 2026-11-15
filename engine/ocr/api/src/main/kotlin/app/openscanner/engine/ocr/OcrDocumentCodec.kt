// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The `ocr.json` record (ARD 7.3, FR-OCR-002).
 *
 * The words live in their own file rather than in the database row, because a dense page is thousands
 * of words and a library list must not read them. The file is the record; the row holds the path and
 * the statistics a list needs.
 *
 * The format is versioned from the first release. A newer build may add fields; an older build reading
 * one must not lose them, which is what [OcrDocumentCodec.unknown] preserves - the same discipline the
 * recipe codec follows, and for the same reason: a document written by a newer version must still open.
 */
@Serializable
data class OcrDocument(
    val version: Int = CURRENT_VERSION,
    val pageId: String,
    val languageTag: String,
    val engine: String,
    val engineVersion: String,
    val userEdited: Boolean = false,
    val lines: List<OcrDocumentLine> = emptyList(),
    /** Version 2: how sharp the text was (M1 1.21-01). Absent in a version 1 file, and for a page too faint to measure. */
    val sharpness: Float? = null,
    /** Version 2 (A3-010): the picture a corrected text's boxes were placed on. Not written for a result that has none. */
    val frame: OcrDocumentFrame? = null,
    /**
     * Version 2 (round 4, O2): set for a page in a script the recogniser did not read. Not written otherwise; an older build
     * ignores it and sees a page with no lines.
     */
    val unreadScript: OcrDocumentUnread? = null,
) {
    companion object {
        /**
         * 2 since M1 1.21: words may carry [OcrDocumentWord.alternatives] and the page a [sharpness]. A version 1 file has
         * neither and decodes the same way, with no alternatives and no sharpness (the migration is the defaults).
         */
        const val CURRENT_VERSION = 2
    }
}

/**
 * The picture a corrected text was placed on (A3-010): the crop's eight floats, `[x0, y0, x1, y1, ...]` in the order top-left,
 * top-right, bottom-right, bottom-left, or none for the whole frame, and the quarter turn.
 */
@Serializable
data class OcrDocumentFrame(
    val corners: List<Float> = emptyList(),
    val rotation: Int = 0,
)

/** A page in a script the recogniser did not read: the script's ISO 15924 code (empty when not told) and the languages tried. */
@Serializable
data class OcrDocumentUnread(
    val script: String = "",
    val languages: List<String> = emptyList(),
)

/** One line in `ocr.json`. */
@Serializable
data class OcrDocumentLine(
    val blockIndex: Int = 0,
    val words: List<OcrDocumentWord> = emptyList(),
)

/** One word in `ocr.json`. Corners are flat `[x0, y0, x1, y1, ...]` to keep the file small. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class OcrDocumentWord(
    val text: String,
    val corners: List<Float>,
    val confidence: Float,
    val lineIndex: Int = 0,
    val blockIndex: Int = 0,
    /** Version 2: other readings of the word, likeliest first. Not written when there are none, which is most words. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val alternatives: List<String> = emptyList(),
)

/**
 * Reads and writes `ocr.json`.
 *
 * Pure: it takes and returns values, so the repository owns the file and this owns the format. That
 * split is what lets the format be tested without a filesystem, and the filesystem be tested without
 * caring about JSON.
 */
object OcrDocumentCodec {
    private val json = Json {
        prettyPrint = false
        // A record written by a newer build has fields this one has never heard of, and it must still
        // decode: ARD 7.3's rule is that a newer version's document opens, not that it opens perfectly.
        // Rejecting the file would lose the whole page's text rather than the one field.
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(result: OcrPageResult): String = json.encodeToString(
        OcrDocument(
            pageId = result.pageId,
            languageTag = result.languageTag,
            engine = result.engine,
            engineVersion = result.engineVersion,
            userEdited = result.userEdited,
            sharpness = result.sharpness,
            frame = result.frame?.let { frame ->
                OcrDocumentFrame(
                    corners = frame.corners?.flatMap { listOf(it.x, it.y) }.orEmpty(),
                    rotation = frame.rotation,
                )
            },
            unreadScript = result.unreadScript?.let { OcrDocumentUnread(it.script, it.languages) },
            lines = result.lines.mapIndexed { index, line ->
                OcrDocumentLine(
                    blockIndex = line.blockIndex,
                    words = line.words.map { word ->
                        OcrDocumentWord(
                            text = word.text,
                            corners = word.corners.flatMap { listOf(it.x, it.y) },
                            confidence = word.confidence,
                            lineIndex = word.lineIndex,
                            blockIndex = word.blockIndex,
                            alternatives = word.alternatives,
                        )
                    },
                )
            },
        ),
    )

    /**
     * Decodes a file.
     *
     * Returns null for anything unreadable rather than throwing: a corrupt `ocr.json` means "this page's
     * text is unavailable", and refusing to open the *document* because one page's text is damaged would
     * be a much worse outcome.
     */
    fun decode(text: String): OcrPageResult? = decodeOrNull(text).getOrNull()

    /**
     * Decodes a file, reporting why it failed.
     *
     * [decode] is the form callers use. This one exists because a silent null is untestable, and a
     * shared `lastFailure` field would report the wrong page's reason the moment two pages decode at
     * once.
     */
    fun decodeOrNull(text: String): Result<OcrPageResult> = runCatching {
        val document = json.decodeFromString<OcrDocument>(text)
        OcrPageResult(
            pageId = document.pageId,
            languageTag = document.languageTag,
            engine = document.engine,
            engineVersion = document.engineVersion,
            userEdited = document.userEdited,
            sharpness = document.sharpness,
            frame = document.frame?.let { frameOf(it) },
            unreadScript = document.unreadScript?.let { UnreadScript(it.script, it.languages) },
            lines = document.lines.map { line ->
                OcrLine(
                    blockIndex = line.blockIndex,
                    words = line.words.map { word ->
                        OcrWord(
                            text = word.text,
                            corners = word.corners.chunked(2).mapNotNull { pair ->
                                if (pair.size == 2) Point(pair[0], pair[1]) else null
                            },
                            confidence = word.confidence,
                            lineIndex = word.lineIndex,
                            blockIndex = word.blockIndex,
                            alternatives = word.alternatives,
                        )
                    },
                )
            },
        )
    }

    /** A stored frame, or null when it is not one this build can place boxes on (an unknown turn, a crop of the wrong size). */
    private fun frameOf(stored: OcrDocumentFrame): OcrFrame? {
        val turn = stored.rotation
        if (turn != 0 && turn != 90 && turn != 180 && turn != 270) return null
        if (stored.corners.isEmpty()) return OcrFrame(corners = null, rotation = turn)
        if (stored.corners.size != 8) return null
        return OcrFrame(corners = stored.corners.chunked(2).map { Point(it[0], it[1]) }, rotation = turn)
    }

    /** True when [text] is a document this build wrote, as opposed to one from a newer version. */
    fun isCurrentVersion(text: String): Boolean =
        runCatching { json.decodeFromString<OcrDocument>(text).version == OcrDocument.CURRENT_VERSION }
            .getOrDefault(false)
}

/**
 * The plain text of a result, in reading order (FR-CNV-004).
 *
 * The TXT export and the search index both use this, so the reading order is decided once, here, rather
 * than differently in two places. Blocks are separated by a blank line, which is what a text editor and
 * a diff tool both expect of a document with paragraphs.
 */
object OcrText {
    /**
     * What separates pages in a document's text.
     *
     * A form feed, which is the character printers and text editors have used for a page break since
     * before any of this existed. A reader that does not understand it shows a blank line, which is the
     * right degradation.
     */
    const val PAGE_SEPARATOR = "\n\n\u000C\n\n"

    fun of(result: OcrPageResult): String {
        if (result.isEmpty) return ""
        val byBlock = result.lines.groupBy { it.blockIndex }.toSortedMap()
        return byBlock.entries.joinToString("\n\n") { (_, lines) ->
            lines.joinToString("\n") { line -> line.text }.trimEnd()
        }.trim()
    }

    /** The words in a searchable form: lowercase, punctuation stripped, one per element. */
    fun tokens(result: OcrPageResult): List<String> = result.words
        .map { word -> word.text.lowercase().trim { character -> !character.isLetterOrDigit() } }
        .filter { it.isNotBlank() }

    /** The pages' texts joined, which is what a whole-document TXT export writes. */
    fun ofDocument(pages: List<OcrPageResult>): String =
        pages.joinToString(PAGE_SEPARATOR) { of(it) }.trim()
}
