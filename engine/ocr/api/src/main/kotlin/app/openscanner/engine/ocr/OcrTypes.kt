// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point

/**
 * One recognised word with where it was found (FR-OCR-002).
 *
 * The box is in **page-relative fractions**, not pixels, for the same reason a detected quad is: the
 * preview the recogniser runs on and the full-resolution render the PDF is built from are different
 * sizes, and a box in pixels would have to be rescaled at every use. Four corners rather than a
 * rectangle because a photographed page is not axis-aligned even after a warp - a line of text on a
 * curved page slopes.
 */
data class OcrWord(
    val text: String,
    /** Corners as fractions of the page, clockwise from the top-left of the text. */
    val corners: List<Point>,
    /** 0-1 from the recogniser. */
    val confidence: Float,
    /** The line this word belongs to, so a reader can reassemble reading order. */
    val lineIndex: Int = 0,
    /** The block (paragraph or column) this word belongs to. */
    val blockIndex: Int = 0,
    /**
     * Other readings of this word the recogniser considered nearly as likely, likeliest first (M1 1.21-02): the same word with
     * one character swapped for the model's second choice at the place it was least sure. Empty for a word it was sure of and
     * for a word a person typed.
     */
    val alternatives: List<String> = emptyList(),
) {
    /** The axis-aligned box containing the word, as `(left, top, right, bottom)` fractions. */
    val bounds: FloatArray
        get() = if (corners.isEmpty()) {
            // A word whose text was corrected by hand may have lost its place on the page; it has no box, not a wrong one.
            floatArrayOf(0f, 0f, 0f, 0f)
        } else {
            floatArrayOf(
                corners.minOf { it.x },
                corners.minOf { it.y },
                corners.maxOf { it.x },
                corners.maxOf { it.y },
            )
        }

    /** True when the box is a plausible word rather than a degenerate quad. */
    val hasUsableBox: Boolean
        get() {
            val box = bounds
            return box[2] - box[0] > 1e-4f && box[3] - box[1] > 1e-4f
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OcrWord) return false
        return text == other.text &&
            corners == other.corners &&
            confidence == other.confidence &&
            lineIndex == other.lineIndex &&
            blockIndex == other.blockIndex &&
            alternatives == other.alternatives
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + corners.hashCode()
        result = 31 * result + confidence.hashCode()
        result = 31 * result + lineIndex
        result = 31 * result + blockIndex
        result = 31 * result + alternatives.hashCode()
        return result
    }
}

/** One recognised line: its words in reading order, which is what the PDF layer draws as a run. */
data class OcrLine(
    val words: List<OcrWord>,
    val blockIndex: Int = 0,
) {
    val text: String get() = words.joinToString(" ") { it.text }

    /** The line's own box, which is what a selection highlight uses. */
    val bounds: FloatArray?
        get() {
            if (words.isEmpty()) return null
            val boxes = words.map { it.bounds }
            return floatArrayOf(
                boxes.minOf { it[0] },
                boxes.minOf { it[1] },
                boxes.maxOf { it[2] },
                boxes.maxOf { it[3] },
            )
        }
}

/**
 * A page found to be in a script the recogniser cannot read (round 4, O2).
 *
 * @property script the script it seems to be in, as an ISO 15924 code ([GREEK], [CJK], [HANGUL], [CYRILLIC], [ARABIC],
 *   [DEVANAGARI]), or [UNKNOWN] when it could not be told reliably.
 * @property languages the languages the page was asked to be read in: once they change (a language added), the page is read again.
 */
data class UnreadScript(val script: String = UNKNOWN, val languages: List<String> = emptyList()) {
    companion object {
        const val UNKNOWN = ""
        const val GREEK = "Grek"

        /** Chinese and Japanese: one pack reads both. */
        const val CJK = "Hani"
        const val HANGUL = "Hang"
        const val CYRILLIC = "Cyrl"
        const val ARABIC = "Arab"
        const val DEVANAGARI = "Deva"
    }
}

/** A page's recognition result. */
data class OcrPageResult(
    val pageId: String,
    /** Reading order: blocks top to bottom, lines left to right within a block. */
    val lines: List<OcrLine>,
    /** The language the recogniser was asked for, as a BCP-47 tag. */
    val languageTag: String,
    val engine: String,
    val engineVersion: String,
    /** True when a person corrected the text, which stops the next OCR pass overwriting it. */
    val userEdited: Boolean = false,
    /**
     * How sharp the text on the page was, 0 to 1, measured by the recogniser on the strips it read (M1 1.21-01); null for a
     * result recorded before it was measured, or for a page too faint to measure.
     */
    val sharpness: Float? = null,
    /**
     * The picture the words' boxes were placed on, recorded when a person corrects the text (A3-010), so that a later crop or
     * turn can carry the boxes over with [OcrFrameMapping]. Null when unknown, which is every result the recogniser produced.
     */
    val frame: OcrFrame? = null,
    /**
     * The quarter turn, clockwise on the screen, that the page's text sat at in the picture the recogniser read (A3-001, round
     * 3): 0 upright, 90 read downwards, 180 upside down, 270 read upwards. The recogniser reads such a page the right way round
     * either way; a non-zero value says the picture itself is turned, which the page's orientation can be corrected from (turn it
     * back anticlockwise by this much). Not stored: it describes the picture as read, and a later render may already be upright.
     */
    val textTurn: Int = 0,
    /**
     * Set when the page is in a script the recogniser that read it does not read (round 4, O2): what it made of the lines was
     * nonsense, so no line is kept, and a screen says the page needs another language rather than that it has no text. Null for
     * a page read in a script the recogniser reads, and for a page with no text.
     */
    val unreadScript: UnreadScript? = null,
) {
    val words: List<OcrWord> get() = lines.flatMap { it.words }

    /** The page's text in reading order, which is what the TXT export and the FTS index want. */
    val text: String get() = lines.joinToString("\n") { it.text }

    /** The mean confidence of the words, or 0 when there are none. */
    val meanConfidence: Float
        get() {
            val all = words
            if (all.isEmpty()) return 0f
            return all.sumOf { it.confidence.toDouble() }.toFloat() / all.size
        }

    /** True when there is nothing to search for or draw. */
    val isEmpty: Boolean get() = lines.isEmpty()

    companion object {
        /** The result of a page with no recognisable text, which is not the same as a failure. */
        fun empty(
            pageId: String,
            languageTag: String,
            engine: String,
            engineVersion: String,
        ): OcrPageResult = OcrPageResult(
            pageId = pageId,
            lines = emptyList(),
            languageTag = languageTag,
            engine = engine,
            engineVersion = engineVersion,
        )
    }
}

/** A part of a page, as `[left, top, right, bottom]` fractions of it. */
data class OcrRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isValid: Boolean
        get() = left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && right > left && bottom > top
}

/** What a recogniser needs to do its work. */
class OcrRequest(
    /** The page's rendered bytes: the recogniser reads the render, never the original (ARD 7.4). */
    val jpeg: ByteArray,
    val pageId: String,
    /** The BCP-47 tags to try, most preferred first. */
    val languageTags: List<String>,
    /** True when the caller only wants the text and not the boxes, which is a cheaper pass. */
    val textOnly: Boolean = false,
    /**
     * Read only this part of the page (M1 1.21-02): a word the person doubts, or a region they drew. The words come back with
     * boxes as fractions of the **whole** page, as they would from a full pass, so the caller can lay them over it.
     */
    val region: OcrRegion? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OcrRequest) return false
        return jpeg.contentEquals(other.jpeg) &&
            pageId == other.pageId &&
            languageTags == other.languageTags &&
            textOnly == other.textOnly &&
            region == other.region
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + pageId.hashCode()
        result = 31 * result + languageTags.hashCode()
        result = 31 * result + textOnly.hashCode()
        result = 31 * result + (region?.hashCode() ?: 0)
        return result
    }
}

/** What a recogniser returns. */
sealed interface OcrOutcome {
    data class Recognised(val result: OcrPageResult) : OcrOutcome

    /**
     * The page had no text.
     *
     * Distinct from [Failed] on purpose: a photograph of a landscape has no text and that is not an
     * error, so the pipeline records an empty result and moves on rather than retrying or reporting.
     */
    data object NoText : OcrOutcome

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : OcrOutcome
}

/**
 * Text recognition (ARD 9, FR-OCR-001).
 *
 * The interface is the plan's, and it exists so the recogniser can change without touching callers:
 * v1.0 plans PaddleOCR on ONNX Runtime, and Phase 13 supplies the in-tree native build its models
 * need. Everything above this line - the OCR job, the searchable PDF, the TXT export, the search
 * index - talks to this interface only.
 *
 * Two properties every implementation must have, because the acceptance criteria measure them:
 *
 * - **boxes are page-relative**, so a result found on a preview applies to a full-resolution render;
 * - **the result is deterministic** for the same bytes and the same language, which is what makes the
 *   OCR cache key in ARD 7.4 sound.
 */
interface TextRecognizer {
    /** The engine's name, recorded in the result and in every OCR cache key. */
    val engine: String

    /** The engine's version, part of every OCR cache key (ARD 7.4). */
    val engineVersion: String

    /** False when this build has no recogniser: no model, no native library, no weights. */
    val isAvailable: Boolean

    /** The language tags this recogniser can handle. An empty list means "whatever it ships with". */
    val supportedLanguages: Set<String>

    /** Recognises the text in a page. */
    suspend fun recognize(request: OcrRequest): OcrOutcome
}

/**
 * The recognisers this build has, keyed by engine name.
 *
 * A registry for the same reason as the detectors and the exporters: the app has no annotation
 * processor, and a learned pass that arrives later should be a new entry rather than an edit to the
 * pipeline.
 */
class RecognizerRegistry(private val recognizers: List<TextRecognizer>) {
    private val byEngine = recognizers.associateBy { it.engine }

    init {
        require(byEngine.size == recognizers.size) {
            "Two recognisers share an engine name: ${recognizers.map { it.engine }}"
        }
    }

    /** The preferred recogniser: the first available one, in the order the app registered them. */
    fun active(): TextRecognizer? = recognizers.firstOrNull { it.isAvailable }

    /** True when no recogniser in this build can run, which the UI reports as "OCR unavailable". */
    val isEmpty: Boolean get() = active() == null

    fun byEngine(name: String): TextRecognizer? = byEngine[name]

    /** Every engine name, for the diagnostics screen. */
    val engines: List<String> get() = recognizers.map { it.engine }
}
