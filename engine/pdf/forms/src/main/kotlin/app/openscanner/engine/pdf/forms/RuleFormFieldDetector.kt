// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.DrawnBoxKind
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The rule-based field detector (M4 4.2, FR-FRM-007), for digital forms and for the drawn parts of scanned ones. It reads three things
 * from a page, and nothing it cannot see:
 *
 * - **underscored runs**: three or more underscores in a row on one line are a blank to write in, and the field is the line above them;
 * - **drawn boxes**: a rectangle with no printed text inside is a field (a square one is a check box, one beside its label);
 * - **drawn lines**: a horizontal rule with no printed text in the line above it is an underlined field.
 *
 * Each candidate takes the label printed beside it ([NearbyLabels]). A candidate over an existing field, or one that overlaps a better
 * candidate, is dropped. The names are suggested from the labels, unique within the form. The result is a proposal: the person accepts
 * or rejects each one, so a wrong guess costs a tap and never changes the file.
 */
class RuleFormFieldDetector : FormFieldDetector {
    override fun detect(page: DetectionPage): List<FieldProposal> {
        val words = NearbyLabels.words(page.text.codePoints, page.text.boxes)
        val ink = Ink.of(page.text)
        val candidates = ArrayList<Candidate>()
        for (rect in underscoreRuns(page.text, ink)) {
            candidates += Candidate(rect, ProposalSource.UNDERSCORES, FormDesignKind.TEXT, UNDERSCORE_CONFIDENCE, rightLabel = false)
        }
        candidates += boxCandidates(page, ink)
        candidates += lineCandidates(page, ink)

        val labelled = candidates
            .filter { !overlapsExisting(it.rect, page.existingBoxes) }
            .map { candidate ->
                val label = labelOf(candidate, words)
                val kind = if (candidate.kind == FormDesignKind.TEXT && label != null && label.contains("signature", ignoreCase = true)) {
                    FormDesignKind.SIGNATURE
                } else {
                    candidate.kind
                }
                val confidence = (candidate.base + if (label != null) LABEL_BONUS else 0f).coerceAtMost(MAX_CONFIDENCE)
                Labelled(candidate.rect, candidate.source, kind, confidence, label.orEmpty())
            }
            .sortedByDescending { it.confidence }

        val kept = ArrayList<Labelled>()
        for (item in labelled) {
            if (kept.none { overlapRatio(it.rect, item.rect) > MAX_OVERLAP }) kept += item
        }
        kept.sortWith(compareBy<Labelled>({ it.rect.top }, { it.rect.left }))

        val taken = HashSet(page.takenNames)
        return kept.map { item ->
            val name = FieldNamer.suggest(item.label.ifEmpty { null }, item.kind, taken)
            taken += name
            FieldProposal(
                page = page.page,
                rect = item.rect,
                kind = item.kind,
                name = name,
                label = item.label,
                source = item.source,
                confidence = item.confidence,
            )
        }
    }

    /** A candidate before its label is known. [rightLabel] is set for a check box, whose label is printed after it. */
    private class Candidate(
        val rect: PdfRect,
        val source: ProposalSource,
        val kind: FormDesignKind,
        val base: Float,
        val rightLabel: Boolean,
    )

    private class Labelled(
        val rect: PdfRect,
        val source: ProposalSource,
        val kind: FormDesignKind,
        val confidence: Float,
        val label: String,
    )

    /** The centres of the characters that are ink: not spaces, not underscores (which mark the blanks), and not empty boxes. */
    private class Ink(private val xs: FloatArray, private val ys: FloatArray) {
        /** Whether any ink lies strictly inside [rect]. */
        fun inside(rect: PdfRect): Boolean {
            for (index in xs.indices) {
                if (xs[index] > rect.left && xs[index] < rect.right && ys[index] > rect.top && ys[index] < rect.bottom) return true
            }
            return false
        }

        companion object {
            fun of(text: PdfPageText): Ink {
                val xs = ArrayList<Float>()
                val ys = ArrayList<Float>()
                for (index in 0 until text.size) {
                    val code = text.codePoints[index]
                    if (code == SPACE || code == PdfPageText.NEWLINE || code == UNDERSCORE) continue
                    val box = text.box(index)
                    if (box.isEmpty) continue
                    xs += (box.left + box.right) / 2f
                    ys += (box.top + box.bottom) / 2f
                }
                return Ink(xs.toFloatArray(), ys.toFloatArray())
            }
        }
    }

    /**
     * The runs of three or more underscores, each as the box a field takes: from the top of the run's characters to their bottom, at least
     * [MIN_FIELD_HEIGHT] tall, so the field sits on the blank. A run that has ink inside its box is printed over, and is not a blank.
     */
    private fun underscoreRuns(text: PdfPageText, ink: Ink): List<PdfRect> {
        val runs = ArrayList<PdfRect>()
        var count = 0
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f

        fun flush() {
            if (count >= MIN_UNDERSCORES) {
                var rect = PdfRect(left, top, right, bottom)
                if (rect.height < MIN_FIELD_HEIGHT) rect = rect.copy(top = rect.bottom - MIN_FIELD_HEIGHT)
                if (!ink.inside(rect)) runs += rect
            }
            count = 0
        }

        for (index in 0 until text.size) {
            val code = text.codePoints[index]
            if (code != UNDERSCORE) {
                flush()
                continue
            }
            val box = text.box(index)
            if (box.isEmpty) {
                flush()
                continue
            }
            val continues = count > 0 &&
                abs(box.bottom - bottom) <= max(1f, box.height * SAME_LINE_SHARE) &&
                box.left - right <= max(1f, box.height * TOUCH_SHARE)
            if (count > 0 && !continues) flush()
            if (count == 0) {
                left = box.left
                top = box.top
                bottom = box.bottom
                right = box.right
            } else {
                top = min(top, box.top)
                bottom = max(bottom, box.bottom)
                right = max(right, box.right)
            }
            count++
        }
        flush()
        return runs
    }

    private fun boxCandidates(page: DetectionPage, ink: Ink): List<Candidate> = page.drawn
        .filter { it.kind == DrawnBoxKind.RECTANGLE }
        .map { it.rect }
        .filter { rect ->
            rect.width >= MIN_BOX && rect.width <= page.size.width * MAX_BOX_WIDTH_SHARE &&
                rect.height >= MIN_BOX && rect.height <= MAX_BOX_HEIGHT && !ink.inside(rect)
        }
        .map { rect ->
            val square = rect.width <= MAX_CHECK_BOX && rect.height <= MAX_CHECK_BOX &&
                abs(rect.width - rect.height) <= SQUARE_TOLERANCE * max(rect.width, rect.height)
            Candidate(
                rect = rect,
                source = ProposalSource.BOX,
                kind = if (square) FormDesignKind.CHECKBOX else FormDesignKind.TEXT,
                base = BOX_CONFIDENCE,
                rightLabel = square,
            )
        }

    private fun lineCandidates(page: DetectionPage, ink: Ink): List<Candidate> = page.drawn
        .filter { it.kind == DrawnBoxKind.LINE }
        .map { it.rect }
        .filter { it.width >= MIN_LINE_WIDTH && it.height <= MAX_LINE_THICKNESS }
        .map { line -> PdfRect(line.left, line.top - LINE_FIELD_HEIGHT, line.right, line.top) }
        .filter { !ink.inside(it) }
        .map { Candidate(it, ProposalSource.LINE, FormDesignKind.TEXT, LINE_CONFIDENCE, rightLabel = false) }

    /** The label of a candidate: the text to its right for a check box, otherwise the text on its left or just above it. */
    private fun labelOf(candidate: Candidate, words: List<PageWord>): String? {
        if (candidate.rightLabel) {
            val right = rightOf(candidate.rect, words)
            if (right != null) return right
        }
        return NearbyLabels.labelFor(candidate.rect, words)
    }

    private fun rightOf(box: PdfRect, words: List<PageWord>): String? {
        val near = words
            .filter { word ->
                word.box.left >= box.right - TOLERANCE &&
                    word.box.left - box.right <= RIGHT_LABEL_GAP &&
                    overlapsVertically(word.box, box)
            }
            .sortedBy { it.box.left }
        val run = ArrayList<PageWord>()
        var previousRight = box.right
        for (word in near) {
            if (run.isNotEmpty() && word.box.left - previousRight > NearbyLabels.MAX_WORD_GAP) break
            run += word
            previousRight = word.box.right
        }
        if (run.isEmpty()) return null
        return run.joinToString(" ") { it.text }.take(NearbyLabels.MAX_LENGTH).trim().ifEmpty { null }
    }

    private fun overlapsVertically(a: PdfRect, b: PdfRect): Boolean {
        val shared = min(a.bottom, b.bottom) - max(a.top, b.top)
        val smaller = min(a.height, b.height)
        return smaller > 0f && shared > smaller / 2f
    }

    private fun overlapsExisting(rect: PdfRect, existing: List<PdfRect>): Boolean {
        val cx = (rect.left + rect.right) / 2f
        val cy = (rect.top + rect.bottom) / 2f
        return existing.any { other ->
            overlapRatio(other, rect) > MAX_OVERLAP ||
                (cx > other.left && cx < other.right && cy > other.top && cy < other.bottom)
        }
    }

    /** The share of the smaller box that the two boxes have in common, from 0 to 1. */
    private fun overlapRatio(a: PdfRect, b: PdfRect): Float {
        val width = min(a.right, b.right) - max(a.left, b.left)
        val height = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (width <= 0f || height <= 0f) return 0f
        val shared = width * height
        val smaller = min(a.width * a.height, b.width * b.height)
        return if (smaller <= 0f) 0f else shared / smaller
    }

    private companion object {
        const val UNDERSCORE: Int = 95
        const val SPACE: Int = 32
        const val MIN_UNDERSCORES: Int = 3
        const val MIN_FIELD_HEIGHT: Float = 12f
        const val SAME_LINE_SHARE: Float = 0.3f
        const val TOUCH_SHARE: Float = 0.25f
        const val MIN_BOX: Float = 8f
        const val MAX_BOX_HEIGHT: Float = 80f
        const val MAX_BOX_WIDTH_SHARE: Float = 0.9f
        const val MAX_CHECK_BOX: Float = 24f
        const val SQUARE_TOLERANCE: Float = 0.2f
        const val MIN_LINE_WIDTH: Float = 30f
        const val MAX_LINE_THICKNESS: Float = 1.5f
        const val LINE_FIELD_HEIGHT: Float = 14f
        const val RIGHT_LABEL_GAP: Float = 80f
        const val TOLERANCE: Float = 2f
        const val MAX_OVERLAP: Float = 0.3f
        const val UNDERSCORE_CONFIDENCE: Float = 0.85f
        const val BOX_CONFIDENCE: Float = 0.8f
        const val LINE_CONFIDENCE: Float = 0.7f
        const val LABEL_BONUS: Float = 0.1f
        const val MAX_CONFIDENCE: Float = 0.95f
    }
}
