// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import ai.onnxruntime.OnnxTensor
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** One character the recogniser emitted, with where in the line it was and how sure the model was. */
internal class RecognisedChar(
    val text: String,
    /** The first and last time step of the model's output that voted for it. */
    val firstStep: Int,
    val lastStep: Int,
    val probability: Float,
    /**
     * The characters the model liked next best at the step it was surest of this one, likeliest first, with their
     * probabilities (M1 1.21-02): the raw material for a word's alternatives. Never the blank or the space.
     */
    val alternatives: List<Pair<String, Float>> = emptyList(),
)

/** A line of text as read: its characters, how many time steps the model's output had, and its content width. */
internal class RecognisedLine(
    val chars: List<RecognisedChar>,
    /** The number of output time steps that cover the line's own pixels (the rest is padding). */
    val contentSteps: Int,
    /** How sharp the strip the line was read from was, 0 to 1, or null when it had too little contrast to say (M1 1.21-01). */
    val sharpness: Float? = null,
    /** The likeliest classes of each step, kept for the beam search of a word's other readings (M1 1.21-02). */
    val tops: CtcBeam.StepTops? = null,
    /** The character of a model class, or null for the blank. */
    val classText: (Int) -> String? = { null },
    /**
     * How much ink each column of the line's strip holds ([ColumnInk]), one value per pixel of the strip's width, or null when the
     * line was not read from a strip. It is what a word's edges are found from ([WordSpan]).
     */
    val ink: FloatArray? = null,
    /** How many pixels of the strip one output step covers; 0 when [ink] is null. */
    val stepPx: Float = 0f,
) {
    val text: String get() = chars.joinToString("") { it.text }
    val confidence: Float get() = if (chars.isEmpty()) 0f else chars.map { it.probability }.average().toFloat()

    fun withSharpness(value: Float?): RecognisedLine = RecognisedLine(chars, contentSteps, value, tops, classText, ink, stepPx)

    /** The line with what is known of the strip it was read from: its sharpness, its columns' ink and a step's width on it. */
    fun onStrip(sharpness: Float?, ink: FloatArray, stepPx: Float): RecognisedLine =
        RecognisedLine(chars, contentSteps, sharpness, tops, classText, ink, stepPx)

    /** The best readings of steps [from]..[to] by beam search, likeliest first; empty when the steps were not kept. */
    fun readings(from: Int, to: Int): List<Pair<String, Float>> =
        tops?.let { CtcBeam.search(it, from, to, classText) }.orEmpty()
}

/**
 * Reads a line of text from a picture of it (M1 1.8-02): PaddleOCR's SVTR/CRNN recogniser with CTC decoding.
 *
 * Each line is cut out of the page along its oriented box and straightened to a strip [HEIGHT] pixels tall - as wide as
 * the line's shape asks, never more than [MAX_WIDTH]. Strips are read in batches of similar width, because a batch is
 * padded to its widest strip and a short line read beside a long one would be mostly padding.
 *
 * The model answers, for every few pixels of width, with a probability for each character of its dictionary plus a
 * "blank". **CTC greedy decoding** takes the likeliest at each step, drops repeats and blanks, and that is the text. The
 * decoder also keeps *where* each character sat in the output, which is what lets a word later be given its own box
 * instead of the whole line's: the recogniser itself only ever sees lines.
 *
 * The dictionary is a text file of one character per line. Index 0 is the blank, indices 1..N are the file's lines, and
 * index N+1 is the space, exactly as PaddleOCR's `CTCLabelDecode` lays them out.
 */
internal class CtcRecogniser(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec,
    private val dictionary: List<String>,
    private val batchSize: Int = DEFAULT_BATCH,
) {
    /**
     * The text of each of [lines], in the same order. A line the model cannot read comes back with no characters.
     *
     * The strips are cut one batch at a time, so only a batch's pixels are held at once rather than every line of the page.
     * [checkCancelled] is called before each batch and throws once the work has been cancelled, which is how a page that is
     * no longer wanted stops using the CPU.
     */
    fun recognise(
        image: PixelImage,
        lines: List<OrientedRect>,
        checkCancelled: () -> Unit = {},
    ): List<RecognisedLine> {
        val widths = lines.map { stripWidth(it) }
        val results = arrayOfNulls<RecognisedLine>(lines.size)
        val order = lines.indices.sortedBy { widths[it] }
        order.chunked(batchSize).forEach { batch ->
            checkCancelled()
            val strips = batch.map { strip(image, lines[it], widths[it]) }
            // Never narrower than PaddleOCR's 320: the model was trained on strips padded at least that far, and a batch of short
            // words read at their own width loses characters at the ends (round 4, O1: FUNSD CER 14.00 -> 13.88 %).
            val width = maxOf(strips.maxOf { it.width }, MIN_BATCH_WIDTH)
            val decoded = run(strips, width)
            batch.forEachIndexed { slot, index -> results[index] = decoded[slot] }
        }
        return results.map { it ?: RecognisedLine(emptyList(), 0) }
    }

    private class Strip(val width: Int, val planes: FloatArray, val sharpness: Float?, val ink: FloatArray)

    /** The width of a line's strip: as wide as the line's shape asks, within [MIN_WIDTH] and [MAX_WIDTH]. */
    private fun stripWidth(rect: OrientedRect): Int =
        ceil(HEIGHT * rect.length / max(rect.height, 1f)).toInt().coerceIn(MIN_WIDTH, MAX_WIDTH)

    private fun strip(image: PixelImage, rect: OrientedRect, width: Int): Strip {
        val planes = FloatArray(PixelImage.CHANNELS * HEIGHT * width)
        val plane = HEIGHT * width
        // A line much taller than the strip is shrunk, so each strip pixel averages a few source pixels (2 x 2 samples).
        val samples = if (rect.height / HEIGHT > SUPERSAMPLE_ABOVE) 2 else 1
        val colour = FloatArray(PixelImage.CHANNELS)
        val sum = FloatArray(PixelImage.CHANNELS)
        for (y in 0 until HEIGHT) {
            for (x in 0 until width) {
                sum.fill(0f)
                for (sy in 0 until samples) {
                    for (sx in 0 until samples) {
                        val along = ((x + (sx + 0.5f) / samples) / width) * 2f - 1f
                        val across = ((y + (sy + 0.5f) / samples) / HEIGHT) * 2f - 1f
                        val p = rect.corner(along, across)
                        image.bilinear(p.x - 0.5f, p.y - 0.5f, colour)
                        for (c in 0 until PixelImage.CHANNELS) sum[c] += colour[c]
                    }
                }
                val n = (samples * samples).toFloat()
                val index = y * width + x
                // R, G, B in `sum`; the model wants B, G, R, each as (v / 255 - 0.5) / 0.5.
                planes[index] = (sum[2] / n / 255f - 0.5f) / 0.5f
                planes[plane + index] = (sum[1] / n / 255f - 0.5f) / 0.5f
                planes[2 * plane + index] = (sum[0] / n / 255f - 0.5f) / 0.5f
            }
        }
        return Strip(width, planes, StripSharpness.measure(planes, width, HEIGHT), ColumnInk.measure(planes, width, HEIGHT))
    }

    private fun run(batch: List<Strip>, width: Int): List<RecognisedLine> {
        val count = batch.size
        val plane = HEIGHT * width
        val input = FloatArray(count * PixelImage.CHANNELS * plane)
        batch.forEachIndexed { n, strip ->
            for (c in 0 until PixelImage.CHANNELS) {
                for (y in 0 until HEIGHT) {
                    System.arraycopy(
                        strip.planes, c * HEIGHT * strip.width + y * strip.width,
                        input, (n * PixelImage.CHANNELS + c) * plane + y * width, strip.width,
                    )
                }
            }
        }
        val shape = longArrayOf(count.toLong(), PixelImage.CHANNELS.toLong(), HEIGHT.toLong(), width.toLong())
        return runtime.withSession(spec, modelBytes, variableShapes = true) { session ->
            OnnxTensor.createTensor(runtime.env, FloatBuffer.wrap(input), shape).use { tensor ->
                session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                    val output = result.get(0) as OnnxTensor
                    val dims = output.info.shape
                    val steps = dims[1].toInt()
                    val classes = dims[2].toInt()
                    val flat = FloatArray(count * steps * classes).also { output.floatBuffer.get(it) }
                    batch.mapIndexed { n, strip ->
                        // Steps past the strip's own pixels are padding; the model answers blank there, but not reading
                        // them at all also saves a wrong guess from being decoded.
                        val content = min(steps, ceil(steps.toFloat() * strip.width / width).toInt())
                        decode(flat, n * steps * classes, content, classes)
                            .onStrip(strip.sharpness, strip.ink, width.toFloat() / steps)
                    }
                }
            }
        }
    }

    /** CTC greedy decoding of [steps] rows of [classes] probabilities starting at [offset]. */
    internal fun decode(flat: FloatArray, offset: Int, steps: Int, classes: Int): RecognisedLine {
        val chars = ArrayList<RecognisedChar>()
        var previous = BLANK
        var start = 0
        var best = 0f
        var bestStep = 0
        var current: Int
        val keep = minOf(CtcBeam.KEEP_PER_STEP, classes)
        val topClasses = Array(steps) { IntArray(keep) }
        val topProbabilities = Array(steps) { FloatArray(keep) }
        fun flush(endStep: Int) {
            if (previous == BLANK) return
            val text = textOf(previous) ?: return
            chars.add(
                RecognisedChar(
                    text, start, endStep, best,
                    alternativesAt(flat, offset + bestStep * classes, classes, previous),
                ),
            )
        }
        for (t in 0 until steps) {
            var argmax = 0
            var top = -1f
            val row = offset + t * classes
            for (c in 0 until classes) {
                val p = flat[row + c]
                if (p > top) {
                    top = p
                    argmax = c
                }
            }
            keepTops(flat, row, classes, topClasses[t], topProbabilities[t])
            current = argmax
            // Two classes that write the same character (the dictionary lists some twice) are one character held over the steps:
            // without this a single glyph the model splits between them reads as a doubled letter.
            val sameCharacter = current != previous && current != BLANK && previous != BLANK &&
                textOf(current) != null && textOf(current) == textOf(previous)
            if (current == previous || sameCharacter) {
                if (top > best) {
                    best = top
                    bestStep = t
                }
            } else {
                flush(t - 1)
                previous = current
                start = t
                best = top
                bestStep = t
            }
        }
        flush(steps - 1)
        return RecognisedLine(chars, steps, tops = CtcBeam.StepTops(topClasses, topProbabilities), classText = ::textOf)
    }

    /** The [into] likeliest classes of the row at [row], likeliest first; a small insertion sort, the row is read once. */
    private fun keepTops(flat: FloatArray, row: Int, classes: Int, into: IntArray, probabilities: FloatArray) {
        probabilities.fill(-1f)
        for (c in 0 until classes) {
            val p = flat[row + c]
            if (p <= probabilities[probabilities.size - 1]) continue
            var i = probabilities.size - 1
            while (i > 0 && probabilities[i - 1] < p) {
                probabilities[i] = probabilities[i - 1]
                into[i] = into[i - 1]
                i--
            }
            probabilities[i] = p
            into[i] = c
        }
    }

    /** The next best characters in the row of probabilities at [row], other than [chosen], the blank and the space. */
    private fun alternativesAt(flat: FloatArray, row: Int, classes: Int, chosen: Int): List<Pair<String, Float>> {
        val found = ArrayList<Pair<String, Float>>(ALTERNATIVES)
        val chosenText = textOf(chosen)
        for (c in 1 until classes) {
            if (c == chosen) continue
            val p = flat[row + c]
            if (p < MIN_ALTERNATIVE) continue
            val text = textOf(c) ?: continue
            // A duplicate class of the chosen character is the same reading, not an alternative to it.
            if (text == " " || text == chosenText) continue
            found.add(text to p)
        }
        return found.sortedByDescending { it.second }.take(ALTERNATIVES)
    }

    /** The character for model class [index], or null for the blank and for anything past the dictionary. */
    private fun textOf(index: Int): String? = when {
        index == BLANK -> null
        index <= dictionary.size -> dictionary[index - 1]
        index == dictionary.size + 1 -> " "
        else -> null
    }

    companion object {
        const val HEIGHT = 48
        const val MIN_WIDTH = 16
        const val MAX_WIDTH = 3200

        /** The narrowest a batch is run at: PaddleOCR's `rec_image_shape` width, 48 x 320. */
        const val MIN_BATCH_WIDTH = 320
        const val DEFAULT_BATCH = 8
        private const val BLANK = 0
        private const val ALTERNATIVES = 3
        private const val MIN_ALTERNATIVE = 0.02f
        private const val SUPERSAMPLE_ABOVE = 1.5f
    }
}
