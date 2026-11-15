// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.ReadingOrder
import app.openscanner.engine.ocr.UnreadScript

/**
 * Detection, recognition and reading order, end to end, on a decoded picture (M1 1.8-02, 1.8-03).
 *
 * This is the whole engine without Android: a [PixelImage] goes in and an [OcrPageResult] comes out, so a host test can
 * run the real models over a rendered page and measure the text it reads. [PaddleRecognizer] only adds decoding a JPEG
 * and finding the model files.
 *
 * ## Words from a line recogniser
 *
 * The recogniser reads *lines*; the rest of the app (selection, the PDF text layer, search highlights) wants *words with
 * boxes*. The CTC decoder knows which output time step each character came from, and a time step is a fixed number of
 * pixels of the line, so a word's box is the stretch of the line between the first step of its first character and the
 * last step of its last. That is not the glyph-exact box of a word detector, but it is within a character of it, and it
 * is what a selection handle and a text layer need.
 */
internal class PaddlePipeline(
    private val detector: DbDetector,
    private val recogniser: CtcRecogniser,
    /** Lines whose mean character probability is below this are noise (a texture, a stain) and are dropped. */
    private val minLineConfidence: Float = MIN_LINE_CONFIDENCE,
    /**
     * Whether the page is judged for a script the recogniser cannot read ([ScriptCheck], round 4, O2). Measured for the bundled
     * Latin model only, so a language pack's pipeline keeps what it reads.
     */
    private val judgesScript: Boolean = false,
) {
    fun recognise(
        image: PixelImage,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
        // [checkCancelled] throws once the caller has been cancelled; it is asked between the stages, where the work can stop.
        checkCancelled: () -> Unit = {},
    ): OcrPageResult {
        var page = readLines(image, checkCancelled)
            ?: return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)
        var evidence = evidenceOf(page)
        if (judgesScript && ScriptCheck.unreadScript(evidence) != null) {
            // A Latin page whose turn the sampled lines did not give away reads as nonsense the way it was read; every line is read
            // the other way round before the page is called unread, and kept that way when it then reads well (FUNSD 83996357 turned
            // 90 degrees: 0.04 as read, 0.88 turned).
            checkCancelled()
            val turned = page.rects.map { it.reversed() }
            val againRead = recogniser.recognise(image, turned, checkCancelled)
            val again = PageLines(turned, againRead, Pt(-page.direction.x, -page.direction.y))
            val againEvidence = evidenceOf(again)
            // Turned, the lines must read well, not only well enough, and as words: a page of another script read backwards is
            // still nonsense, and some of it passes for letters (a Cyrillic photo turned round read "od o Gdo eod o od ood").
            val readsTurned = ScriptCheck.readShare(againEvidence) >= ScriptCheck.TURNED_MIN_READ_SHARE &&
                ScriptCheck.meanWordLength(againEvidence) >= ScriptCheck.TURNED_MIN_WORD_LENGTH
            if (readsTurned && ScriptCheck.unreadScript(againEvidence) == null) {
                page = again
                evidence = againEvidence
            }
        }
        val rects = page.rects
        val read = page.read
        val direction = page.direction
        if (judgesScript) {
            // A page in a script the recogniser does not read keeps nothing: what it made of the lines is nonsense, and a page that
            // says so is better than one whose search, text layer and Text tab hold the nonsense (DT3-S2-05).
            ScriptCheck.unreadScript(evidence)?.let { script ->
                return OcrPageResult.empty(pageId, languageTag, engine, engineVersion).copy(unreadScript = UnreadScript(script))
            }
        }
        // On a page that is read, a few lines of another script read as symbols are dropped as well, and the page's own lines stay.
        val kept = rects.indices.filter { i -> isText(read[i]) && !(judgesScript && ScriptCheck.isJunk(evidence[i])) }
        if (kept.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)

        // Reading order is decided in one unit on both axes (the page height), so a gutter and a line height are comparable
        // (A3b-001). Page fractions would divide x by the width and y by the height, which cut a gutter at about 1.06 line
        // heights on an A4 portrait and at about 2.1 on a landscape page. The boxes are taken in the text's own frame, so a page
        // upside down or on its side is read from the top of its text. The words' own boxes below stay in page fractions.
        val unit = image.height.toFloat()
        val boxes = kept.map { i -> LineDirection.readingBox(rects[i], direction, unit) }
        val lines = ArrayList<OcrLine>()
        var lineIndex = 0
        ReadingOrder.blocks(boxes).forEachIndexed { blockIndex, block ->
            for (slot in block.lines) {
                val i = kept[slot]
                val words = wordsOf(read[i], rects[i], image, lineIndex, blockIndex)
                if (words.isNotEmpty()) {
                    lines.add(OcrLine(words, blockIndex))
                    lineIndex++
                }
            }
        }
        return OcrPageResult(
            pageId = pageId,
            lines = lines,
            languageTag = languageTag,
            engine = engine,
            engineVersion = engineVersion,
            sharpness = pageSharpness(kept.map { read[it] }),
            textTurn = LineDirection.quarterTurn(direction),
        )
    }

    private fun evidenceOf(page: PageLines): List<ScriptCheck.Line> = page.rects.indices.map { i ->
        ScriptCheck.Line(page.read[i].text, page.read[i].confidence, page.rects[i].length, page.rects[i].height)
    }

    /** Every line the detector found on a page, read, and the way the page's text runs. */
    internal class PageLines(val rects: List<OrientedRect>, val read: List<RecognisedLine>, val direction: Pt)

    /** Finds and reads every line of [image], turned round when the page's text runs the other way; null when it has no lines. */
    internal fun readLines(image: PixelImage, checkCancelled: () -> Unit = {}): PageLines? {
        val found = detector.detect(image)
        checkCancelled()
        if (found.isEmpty()) return null

        // Every line of the page is made to run the same way first; whether that way or its opposite is the right one is then
        // the recogniser's call (A3-001, round 3).
        var direction = LineDirection.dominant(found)
        var rects = LineDirection.aligned(found, direction)
        var read = recogniser.recognise(image, rects, checkCancelled)
        turnedRound(image, rects, read, checkCancelled)?.let { (turnedRects, turnedRead) ->
            direction = Pt(-direction.x, -direction.y)
            rects = turnedRects
            read = turnedRead
        }
        return PageLines(rects, read, direction)
    }

    /**
     * The page's lines turned round and read again, when the page's text runs the other way (A3-001, round 3), or null when it
     * runs the way it was read.
     *
     * The detector cannot tell a line from the same line upside down, so a page that reached the recogniser upside down (or on
     * its side, read from the wrong end) was read as nonsense: "¿snonuquco pasand o" for "SIMPLE PRESENT OR PRESENT CONTINUOUS?"
     * on the 2026-10-31 device pass. The recogniser itself is the judge: its [TURN_SAMPLE] longest lines are read the other way
     * too, and when that reading is surer by [TURN_MARGIN] on average (each line weighed by its length, so a long line counts for
     * more than a stray mark read as one letter), every line is turned. A page read with confidence above [TURN_CHECK_BELOW] is the
     * right way up and is not checked, so an ordinary page costs nothing extra.
     */
    private fun turnedRound(
        image: PixelImage,
        rects: List<OrientedRect>,
        read: List<RecognisedLine>,
        checkCancelled: () -> Unit,
    ): Pair<List<OrientedRect>, List<RecognisedLine>>? {
        val sample = rects.indices.sortedByDescending { rects[it].length }.take(TURN_SAMPLE)
        val forward = sample.map { read[it].confidence }
        val weights = sample.map { rects[it].length }
        if (weighted(forward, weights) >= TURN_CHECK_BELOW) return null
        checkCancelled()
        val back = recogniser.recognise(image, sample.map { rects[it].reversed() }, checkCancelled)
        if (!readsBetterTurned(forward, back.map { it.confidence }, weights)) return null
        val turned = rects.map { it.reversed() }
        val byIndex = HashMap<Int, RecognisedLine>()
        sample.forEachIndexed { slot, index -> byIndex[index] = back[slot] }
        val rest = turned.indices.filter { it !in byIndex }
        if (rest.isNotEmpty()) {
            val restRead = recogniser.recognise(image, rest.map { turned[it] }, checkCancelled)
            rest.forEachIndexed { slot, index -> byIndex[index] = restRead[slot] }
        }
        return turned to turned.indices.map { byIndex.getValue(it) }
    }

    /**
     * True when a line is text: read with at least [minLineConfidence], and with at least one letter or digit. A script the model
     * does not have (Cyrillic or Persian on the Latin model) comes out as spaces, commas and full stops read with high confidence,
     * which is not text and must not become a document's first line or a search hit.
     */
    private fun isText(line: RecognisedLine): Boolean =
        line.confidence >= minLineConfidence && line.text.any { it.isLetterOrDigit() }

    /**
     * Reads only [region] of [image] (M1 1.21-02): the part is cut out, read like a page of its own, and the words are put
     * back where they were on the whole page. A region too small for the detector to find anything in is read as one line, which
     * is what a single word the person pointed at is.
     */
    fun recogniseRegion(
        image: PixelImage,
        region: OcrRegion,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
        checkCancelled: () -> Unit = {},
    ): OcrPageResult {
        val left = (region.left * image.width).toInt().coerceIn(0, image.width - 1)
        val top = (region.top * image.height).toInt().coerceIn(0, image.height - 1)
        val right = (region.right * image.width).toInt().coerceIn(left + 1, image.width)
        val bottom = (region.bottom * image.height).toInt().coerceIn(top + 1, image.height)
        val crop = image.crop(left, top, right - left, bottom - top)
        val local = recognise(crop, pageId, languageTag, engine, engineVersion, checkCancelled)
        // A part in a script the recogniser does not read stays unread: read as one line, it would be the same nonsense.
        val result = if (local.isEmpty && local.unreadScript == null) {
            readAsOneLine(crop, pageId, languageTag, engine, engineVersion, checkCancelled)
        } else {
            local
        }
        // Back to fractions of the whole page: the crop's fraction scaled to the region's share of the page, then shifted.
        val sx = (right - left).toFloat() / image.width
        val sy = (bottom - top).toFloat() / image.height
        val ox = left.toFloat() / image.width
        val oy = top.toFloat() / image.height
        return result.copy(
            lines = result.lines.map { line ->
                line.copy(
                    words = line.words.map { word ->
                        word.copy(corners = word.corners.map { Point(ox + it.x * sx, oy + it.y * sy) })
                    },
                )
            },
        )
    }

    /** The whole of [crop] read as a single line of text, for a region the detector found no line in. */
    private fun readAsOneLine(
        crop: PixelImage,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
        checkCancelled: () -> Unit,
    ): OcrPageResult {
        val rect = OrientedRect(
            center = Pt(crop.width / 2f, crop.height / 2f),
            u = Pt(1f, 0f),
            v = Pt(0f, 1f),
            halfLength = crop.width / 2f,
            halfHeight = crop.height / 2f,
        )
        val line = recogniser.recognise(crop, listOf(rect), checkCancelled).first()
        if (line.text.isBlank()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)
        val words = wordsOf(line, rect, crop, 0, 0)
        if (words.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)
        return OcrPageResult(
            pageId = pageId,
            lines = listOf(OcrLine(words, 0)),
            languageTag = languageTag,
            engine = engine,
            engineVersion = engineVersion,
            sharpness = line.sharpness,
        )
    }

    /** The page's sharpness: the middle of the lines' own, so a few blurred lines (a stain, a fold) do not decide it. */
    private fun pageSharpness(lines: List<RecognisedLine>): Float? {
        val values = lines.mapNotNull { it.sharpness }.sorted()
        if (values.size < MIN_SHARPNESS_LINES) return values.firstOrNull()
        return values[values.size / 2]
    }

    private fun wordsOf(
        line: RecognisedLine,
        rect: OrientedRect,
        image: PixelImage,
        lineIndex: Int,
        blockIndex: Int,
    ): List<OcrWord> {
        val steps = line.contentSteps.coerceAtLeast(1)
        val groups = ArrayList<List<RecognisedChar>>()
        var open = ArrayList<RecognisedChar>()
        for (char in line.chars) {
            if (char.text == " ") {
                if (open.isNotEmpty()) groups.add(open)
                open = ArrayList()
            } else {
                open.add(char)
            }
        }
        if (open.isNotEmpty()) groups.add(open)

        // Where each word starts and ends along the line: from the strip's own pixels where they show the spaces, else from the steps.
        val spans = WordSpan.along(groups.map { it.first().firstStep..it.last().lastStep }, steps, line.ink, line.stepPx)
        val words = ArrayList<OcrWord>()
        groups.forEachIndexed { index, chars ->
            val (x0, x1) = spans[index]
            val corners = listOf(
                rect.corner(x0 * 2f - 1f, -1f),
                rect.corner(x1 * 2f - 1f, -1f),
                rect.corner(x1 * 2f - 1f, 1f),
                rect.corner(x0 * 2f - 1f, 1f),
                // A word at the page's edge reaches no further than the page.
            ).map { Point((it.x / image.width).coerceIn(0f, 1f), (it.y / image.height).coerceIn(0f, 1f)) }
            words.add(
                OcrWord(
                    text = chars.joinToString("") { it.text },
                    corners = corners,
                    confidence = chars.map { it.probability }.average().toFloat(),
                    lineIndex = lineIndex,
                    blockIndex = blockIndex,
                    alternatives = alternativesOf(chars, line),
                ),
            )
        }
        return words
    }

    /**
     * Other readings of a word the model was not sure of, at most [MAX_ALTERNATIVES], and none for a word it was sure of.
     *
     * First the beam search's readings of the word's own stretch of the line ([CtcBeam]), which can differ from the greedy
     * reading in several places at once; then, to fill up, the word with one character swapped for the model's next best at that
     * place, a swap counting only when the second choice was a real contender (at least [MIN_RATIO] as likely as the first).
     */
    private fun alternativesOf(chars: List<RecognisedChar>, line: RecognisedLine): List<String> {
        val confidence = chars.map { it.probability }.average().toFloat()
        if (confidence >= SURE) return emptyList()
        val original = chars.joinToString("") { it.text }
        val beam = line.readings(chars.first().firstStep, chars.last().lastStep)
            .filter { (text, share) -> text != original && share >= MIN_BEAM_SHARE }
            .map { it.first }
        val options = ArrayList<Pair<Float, String>>()
        chars.forEachIndexed { index, char ->
            for ((text, probability) in char.alternatives) {
                val ratio = probability / char.probability.coerceAtLeast(MIN_PROBABILITY)
                if (ratio < MIN_RATIO) continue
                val swapped = chars.mapIndexed { i, c -> if (i == index) text else c.text }.joinToString("")
                if (swapped != original) options.add(ratio to swapped)
            }
        }
        val swaps = options.sortedByDescending { it.first }.map { it.second }
        return (beam + swaps).distinct().take(MAX_ALTERNATIVES)
    }

    internal companion object {
        /**
         * True when the lines read turned round ([back]) are surer than the same lines read as found ([forward]), by more than
         * [TURN_MARGIN] on average, and read turned with at least [TURN_MIN_CONFIDENCE]: a page in a script the model does not
         * have is nonsense both ways, and one way being a little less nonsensical is no reason to say the page is turned. The three
         * lists are the same lines, in the same order; the averages are weighed by [weights] (the lines' lengths), so on a blurred
         * page whose one readable line is its heading, a dash and a speck read as single letters do not outvote the heading.
         */
        fun readsBetterTurned(forward: List<Float>, back: List<Float>, weights: List<Float> = forward.map { 1f }): Boolean {
            if (forward.isEmpty() || back.size != forward.size || weights.size != forward.size) return false
            val turned = weighted(back, weights)
            return turned >= TURN_MIN_CONFIDENCE && turned > weighted(forward, weights) + TURN_MARGIN
        }

        /** The mean of [values] weighed by [weights]; the plain mean when the weights add up to nothing. */
        fun weighted(values: List<Float>, weights: List<Float>): Float {
            val total = weights.sum()
            if (total <= 0f) return values.average().toFloat()
            return values.indices.sumOf { values[it].toDouble() * weights[it] }.toFloat() / total
        }

        /** How many of a page's longest lines are read both ways to decide which way up its text is. */
        const val TURN_SAMPLE = 6

        /** A page whose sampled lines are read at least this surely is the right way up, and is not read the other way. */
        const val TURN_CHECK_BELOW = 0.9f

        /** How much surer, on average, the other way must be read before the page's lines are turned. */
        const val TURN_MARGIN = 0.1f

        /** The least mean confidence of the turned reading for the page to be turned. */
        const val TURN_MIN_CONFIDENCE = 0.6f

        /**
         * PaddleOCR's own `drop_score` (A3-008, round 3). Measured on 30 CORD receipts (bag of words): 0.4 kept recall 0.773 at
         * precision 0.780, 0.5 the same recall at 0.798; 0.6 starts to lose blurred words.
         */
        private const val MIN_LINE_CONFIDENCE = 0.5f
        const val SURE = 0.93f
        const val MIN_RATIO = 0.04f
        const val MIN_PROBABILITY = 0.001f
        const val MAX_ALTERNATIVES = 3

        /** A beam reading is offered when it holds at least this share of the probability of the readings found. */
        const val MIN_BEAM_SHARE = 0.03f
        const val MIN_SHARPNESS_LINES = 3
    }
}
