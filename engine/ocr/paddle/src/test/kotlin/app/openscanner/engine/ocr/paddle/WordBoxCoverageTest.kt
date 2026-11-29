// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File

/**
 * A word's box covers the word's ink (round 4, DT7-C1).
 *
 * The share-safe copy paints a black bar over the boxes of the words of a card number, and a redaction clears them, so a box
 * that stops inside the first or the last letter leaves part of that letter to read. The recogniser only says at which of its
 * output steps a letter was read, which is somewhere inside the letter, never at its edge. On a line of ordinary print that is a
 * pixel or two; on a card held close to the camera a digit is a tenth of the page wide and half of the first digit showed.
 *
 * The lines are drawn here, so where each word's ink starts and ends is known exactly.
 */
class WordBoxCoverageTest {
    private fun file(path: String) = File("src/main/assets/$path").readBytes()

    private fun pipeline(): PaddlePipeline {
        val dictionary = String(file(PaddleRecognizer.DICTIONARY_PATH), Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        val detector = DbDetector(runtime, { file(PaddleRecognizer.DETECTOR_PATH) }, PaddleRecognizer.DETECTOR_SPEC)
        val recogniser = CtcRecogniser(runtime, { file(PaddleRecognizer.RECOGNISER_PATH) }, PaddleRecognizer.RECOGNISER_SPEC, dictionary)
        return PaddlePipeline(detector, recogniser, judgesScript = true)
    }

    /** One drawn word: its text and the left and right ends of its ink, in pixels. */
    private class Drawn(val text: String, val left: Float, val right: Float, val height: Float)

    private class Sheet(val image: PixelImage, val words: List<Drawn>, val name: String)

    /**
     * A white sheet with [lines] drawn in black, each `(text, size in pixels, baseline y)`, from [margin]. The sheet is [width] wide,
     * or wider when a line and its margins need it: the logical faces are different fonts on each system (Arial on Windows, the
     * wider DejaVu on a Linux CI runner), and a line drawn past the edge would lose its last word before the recogniser saw it.
     */
    private fun sheet(
        name: String,
        minWidth: Int,
        height: Int,
        margin: Int,
        lines: List<Triple<String, Int, Int>>,
        face: String = Font.SANS_SERIF,
        style: Int = Font.BOLD,
    ): Sheet {
        val measure = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
        measure.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val widest = lines.maxOf { (text, size, _) -> Font(face, style, size).getStringBounds(text, measure.fontRenderContext).width }
        measure.dispose()
        val width = maxOf(minWidth, kotlin.math.ceil(widest).toInt() + 2 * margin)
        val picture = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = picture.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.color = Color.BLACK
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val drawn = ArrayList<Drawn>()
        for ((text, size, baseline) in lines) {
            val font = Font(face, style, size)
            g.font = font
            val context = g.fontRenderContext
            val space = font.getStringBounds(" ", context).width.toFloat()
            var x = margin.toFloat()
            for (word in text.split(' ')) {
                val glyphs = font.createGlyphVector(context, word)
                val ink = glyphs.visualBounds
                g.drawGlyphVector(glyphs, x, baseline.toFloat())
                drawn += Drawn(word, x + ink.x.toFloat(), x + (ink.x + ink.width).toFloat(), ink.height.toFloat())
                x += font.getStringBounds(word, context).width.toFloat() + space
            }
        }
        g.dispose()
        val pixels = IntArray(width * height)
        picture.getRGB(0, 0, width, height, pixels, 0, width)
        return Sheet(PixelImage(width, height, pixels), drawn, name)
    }

    private fun sheets(): List<Sheet> = listOf(
        // The card of the device check: a heading and the number in large type.
        sheet("large", 1200, 1600, 100, listOf(Triple("Card number", 110, 390), Triple("4111 1111 1111 1111", 100, 610))),
        // A card held close: the number is nearly the width of the picture.
        sheet("close", 1600, 1000, 90, listOf(Triple("VALID THRU 12/29", 60, 300), Triple("5500 0000 0000 0004", 130, 560))),
        // A number in the middle of a line, with words on both sides of it.
        sheet("inline", 1600, 1200, 80, listOf(Triple("Card 4111 1111 1111 1111 exp 12/29", 60, 400))),
        // Wide letters at both ends of a word: a letter is read near its middle, and the middle of a W is far from its edge.
        sheet(
            "wide",
            1800,
            1200,
            80,
            listOf(Triple("MAMMOTH 4111 1111 1111 1111 WIDOW", 70, 300), Triple("William Marsh 5500 0000 0000 0004", 70, 520)),
        ),
        // The same in a serif face at ordinary weight, with small wide letters at the ends of words.
        sheet(
            "serif",
            1800,
            1200,
            80,
            listOf(Triple("Mellow Window 4111 1111 1111 1111 from Tom", 60, 300)),
            face = Font.SERIF,
            style = Font.PLAIN,
        ),
        // Ordinary print.
        sheet(
            "print",
            1240,
            1754,
            120,
            listOf(
                Triple("Please charge card 4111 1111 1111 1111 for the order", 28, 300),
                Triple("or call +44 20 7946 0958 before Friday", 28, 360),
            ),
        ),
    )

    @Test
    fun a_words_box_covers_the_ink_of_its_first_and_last_letters() {
        val pipeline = pipeline()
        val failures = ArrayList<String>()
        for (sheet in sheets()) {
            val result = pipeline.recognise(sheet.image, sheet.name, "en", "paddleocr", "test")
            val read: List<OcrWord> = result.lines.flatMap { it.words }
            val used = HashSet<Int>()
            for (drawn in sheet.words) {
                // The read word with this text nearest to where it was drawn (a card number repeats its groups).
                val index = read.indices
                    .filter { it !in used && read[it].text == drawn.text }
                    .minByOrNull { kotlin.math.abs(read[it].bounds[0] * sheet.image.width - drawn.left) }
                if (index == null) {
                    failures += "${sheet.name}: '${drawn.text}' was not read (read: ${read.joinToString(" ") { it.text }})"
                    continue
                }
                used += index
                val box = read[index].bounds
                val left = box[0] * sheet.image.width
                val right = box[2] * sheet.image.width
                val showsLeft = left - drawn.left
                val showsRight = drawn.right - right
                println(
                    "BOX ${sheet.name} '${drawn.text}' ink ${drawn.left.toInt()}..${drawn.right.toInt()} " +
                        "box ${left.toInt()}..${right.toInt()} shows left ${"%.1f".format(showsLeft)} right ${"%.1f".format(showsRight)} " +
                        "(letter height ${drawn.height.toInt()})",
                )
                // A pixel of anti-aliased edge is not a letter to read.
                if (showsLeft > EDGE || showsRight > EDGE) {
                    failures += "${sheet.name}: '${drawn.text}' shows ${"%.1f".format(showsLeft)} px on the left and " +
                        "${"%.1f".format(showsRight)} px on the right of its box"
                }
            }
        }
        assertWithMessage(failures.joinToString("\n")).that(failures).isEmpty()
    }

    companion object {
        private const val EDGE = 1.5f
        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
