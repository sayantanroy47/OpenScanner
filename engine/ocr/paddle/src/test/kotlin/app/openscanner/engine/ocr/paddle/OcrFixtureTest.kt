// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrPageResult
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * The real models over rendered pages, through ONNX Runtime's desktop build (M1 1.8-02, 1.8-11).
 *
 * The pages are made by `tools/ocr/make_fixtures.py` from known text, so the reference is exact; this test measures
 * the **character error rate** of what the engine reads against it, and the order it reads in. The thresholds are what
 * the engine measured on its first run, set a little above it: a regression shows up, and a number is not claimed
 * that the engine did not earn. They are measurements on *rendered* pages, not on photographs, and `docs/models.md` says so.
 */
class OcrFixtureTest {
    private fun file(path: String) = File("src/main/assets/$path").readBytes()

    private fun dictionary() =
        String(file(PaddleRecognizer.DICTIONARY_PATH), Charsets.UTF_8).lines().filter { it.isNotEmpty() }

    private fun pipeline(): PaddlePipeline {
        val detector = DbDetector(runtime, { file(PaddleRecognizer.DETECTOR_PATH) }, PaddleRecognizer.DETECTOR_SPEC)
        val recogniser = CtcRecogniser(
            runtime,
            { file(PaddleRecognizer.RECOGNISER_PATH) },
            PaddleRecognizer.RECOGNISER_SPEC,
            dictionary(),
        )
        return PaddlePipeline(detector, recogniser)
    }

    private class Page(val file: String, val lines: List<String>, val difficulty: String?)

    private fun pages(): List<Page> {
        val text = File("src/test/resources/ocr/manifest.json").readText(Charsets.UTF_8)
        return Json.parseToJsonElement(text).jsonArray.map { element ->
            val entry = element.jsonObject
            Page(
                file = entry.getValue("file").jsonPrimitive.content,
                lines = entry.getValue("lines").jsonArray.map { it.jsonPrimitive.content },
                difficulty = entry["difficulty"]?.jsonPrimitive?.content,
            )
        }
    }

    private fun read(page: Page): OcrPageResult {
        val png = ImageIO.read(File("src/test/resources/ocr/${page.file}"))
        val pixels = IntArray(png.width * png.height)
        png.getRGB(0, 0, png.width, png.height, pixels, 0, png.width)
        val started = System.nanoTime()
        val image = PixelImage(png.width, png.height, pixels)
        val result = pipeline().recognise(image, page.file, "en", "paddleocr", "test")
        println("OCR ${page.file}: ${(System.nanoTime() - started) / 1_000_000} ms, ${result.lines.size} lines")
        return result
    }

    private fun normalised(text: String) = text.replace(Regex("\\s+"), " ").trim()

    /** Levenshtein distance over characters. */
    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
                )
            }
            previous = current
        }
        return previous[b.length]
    }

    private fun cer(page: Page, result: OcrPageResult): Double {
        val expected = normalised(page.lines.joinToString(" "))
        val actual = normalised(result.text.replace('\n', ' '))
        return distance(expected, actual).toDouble() / expected.length
    }

    @Test
    fun every_page_is_read_with_a_low_character_error_rate_in_reading_order() {
        val failures = mutableListOf<String>()
        pages().forEach { page ->
            val result = read(page)
            val error = cer(page, result)
            println("CER ${page.file}: ${"%.4f".format(error)}")
            if (error > 0.0) println("READ ${page.file}: ${result.lines.joinToString(" | ") { it.text }}")
            val limit = when (page.difficulty) {
                "photo" -> PHOTO_LIMIT
                "small" -> SMALL_LIMIT
                else -> CLEAN_LIMIT
            }
            if (error > limit) failures += "${page.file}: CER ${"%.3f".format(error)} > $limit"
        }
        assertThat(failures).isEmpty()
    }

    @Test
    fun accented_characters_and_currency_survive() {
        val page = pages().first { it.file == "european_calibri.png" }
        val text = normalised(read(page).text.replace('\n', ' '))

        val wanted =
            listOf("Müller", "Königsallee", "Düsseldorf", "€", "García", "Alcalá", "été", "Orléans", "Besançon")
        wanted.forEach { assertThat(text).contains(it) }
    }

    @Test
    fun a_word_has_a_box_inside_its_line_and_the_boxes_run_left_to_right() {
        val page = pages().first { it.file == "prose_georgia.png" }
        val result = read(page)
        val line = result.lines.first()

        assertThat(line.words.size).isGreaterThan(3)
        line.words.forEach { word ->
            val box = word.bounds
            assertThat(box[0]).isAtLeast(0f)
            assertThat(box[2]).isAtMost(1f)
            assertThat(box[2]).isGreaterThan(box[0])
        }
        assertThat(line.words.map { it.bounds[0] }).isInStrictOrder()
        // The first word of the page starts near the left margin and near the top.
        assertThat(line.words.first().bounds[0]).isWithin(0.03f).of(150f / 1654f)
        assertThat(line.words.first().bounds[1]).isWithin(0.03f).of(200f / 2339f)
    }

    @Test
    fun two_columns_are_read_left_column_first() {
        val page = pages().first { it.file == "two_columns.png" }
        val result = read(page)

        val firstRight = result.lines.indexOfFirst { it.bounds!![0] > 0.4f }
        assertThat(firstRight).isGreaterThan(0)
        assertThat(result.lines.drop(firstRight).all { it.bounds!![0] > 0.4f }).isTrue()
        assertThat(result.lines.take(firstRight).all { it.bounds!![0] < 0.4f }).isTrue()
    }

    @Test
    fun the_dictionary_matches_the_models_output() {
        val dictionary = dictionary()
        val session = runtime.session(PaddleRecognizer.RECOGNISER_SPEC) { file(PaddleRecognizer.RECOGNISER_PATH) }
        val classes = session.outputInfo.values.first().info.let { (it as ai.onnxruntime.TensorInfo).shape.last() }

        // The blank, every dictionary line, and the space.
        assertThat(classes).isEqualTo(dictionary.size + 2L)
    }

    companion object {
        // Set a little above what the engine measured on its first run over these pages (see the test's KDoc).
        const val CLEAN_LIMIT = 0.03
        const val PHOTO_LIMIT = 0.06
        const val SMALL_LIMIT = 0.08

        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
