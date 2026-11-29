// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.TierPolicy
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

    private fun pipeline(
        longSide: Int = DbDetector.DEFAULT_LONG_SIDE,
        batch: Int = CtcRecogniser.DEFAULT_BATCH,
        runPixels: Long = Long.MAX_VALUE,
    ): PaddlePipeline {
        val detector = DbDetector(
            runtime,
            { file(PaddleRecognizer.DETECTOR_PATH) },
            PaddleRecognizer.DETECTOR_SPEC,
            longSide = longSide,
            maxRunPixels = runPixels,
        )
        val recogniser = CtcRecogniser(
            runtime,
            { file(PaddleRecognizer.RECOGNISER_PATH) },
            PaddleRecognizer.RECOGNISER_SPEC,
            dictionary(),
            batchSize = batch,
        )
        // The bundled Latin model's pipeline, as the app runs it: a page is judged for a script it cannot read (round 4, O2).
        return PaddlePipeline(detector, recogniser, judgesScript = true)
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

    private fun read(page: Page, pipeline: PaddlePipeline = pipeline(), maxEdge: Int = Int.MAX_VALUE): OcrPageResult {
        val png = ImageIO.read(File("src/test/resources/ocr/${page.file}"))
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(png.width, png.height))
        val width = (png.width * scale).toInt()
        val height = (png.height * scale).toInt()
        val shown = if (scale < 1.0) {
            java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB).also {
                it.createGraphics().apply {
                    setRenderingHint(
                        java.awt.RenderingHints.KEY_INTERPOLATION,
                        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
                    )
                    drawImage(png, 0, 0, width, height, null)
                    dispose()
                }
            }
        } else {
            png
        }
        val pixels = IntArray(shown.width * shown.height)
        shown.getRGB(0, 0, shown.width, shown.height, pixels, 0, shown.width)
        val started = System.nanoTime()
        val image = PixelImage(shown.width, shown.height, pixels)
        val result = pipeline.recognise(image, page.file, "en", "paddleocr", "test")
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
    fun the_lite_tiers_smaller_detector_picture_and_batches_read_the_pages_as_well() {
        // The Lite policy (M1 1.24-01): the detector shown 960 pixels, the page decoded to 2000, two lines to a run.
        val lite = TierPolicy.of(DeviceTier.T0_LITE)
        val liteReader = pipeline(lite.textDetectionLongSide, lite.recognitionBatchSize, lite.textDetectionRunPixels)
        val failures = mutableListOf<String>()
        var standard = 0.0
        var smaller = 0.0
        pages().forEach { page ->
            val usual = cer(page, read(page))
            val small = cer(page, read(page, liteReader, lite.recognitionMaxEdgePx))
            println("LITE CER ${page.file}: standard ${"%.4f".format(usual)}, lite ${"%.4f".format(small)}")
            standard += usual
            smaller += small
            val limit = when (page.difficulty) {
                "photo" -> PHOTO_LIMIT
                "small" -> SMALL_LIMIT
                else -> CLEAN_LIMIT
            }
            if (small > limit) failures += "${page.file}: lite CER ${"%.3f".format(small)} > $limit"
        }
        val count = pages().size
        println("LITE CER mean: standard ${"%.4f".format(standard / count)}, lite ${"%.4f".format(smaller / count)}")
        assertThat(failures).isEmpty()
        assertThat(smaller / pages().size).isAtMost(standard / pages().size + LITE_MEAN_MARGIN)
    }

    @Test
    fun a_page_detected_in_bands_reads_as_it_does_whole() {
        // The Lite tier runs the detector in bands to hold its memory (M1 1.24-02); every page must lose nothing by it.
        val lite = TierPolicy.of(DeviceTier.T0_LITE)
        val whole = pipeline(lite.textDetectionLongSide)
        val banded = pipeline(lite.textDetectionLongSide, runPixels = lite.textDetectionRunPixels)
        val failures = mutableListOf<String>()
        pages().forEach { page ->
            val one = read(page, whole)
            val bands = read(page, banded)
            val oneError = cer(page, one)
            val bandsError = cer(page, bands)
            val whole = "whole ${"%.4f".format(oneError)} (${one.lines.size} lines)"
            val inBands = "bands ${"%.4f".format(bandsError)} (${bands.lines.size} lines)"
            println("BANDS ${page.file}: $whole, $inBands")
            if (bandsError > oneError + BANDS_MARGIN) failures += "${page.file}: $inBands, $whole"
            if (bands.lines.size < one.lines.size) failures += "${page.file}: ${bands.lines.size} lines in bands, ${one.lines.size} whole"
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

    /** [image] turned [quarters] quarter turns clockwise, as a page reaches the recogniser when its orientation was missed. */
    private fun turned(image: PixelImage, quarters: Int): PixelImage {
        var w = image.width
        var h = image.height
        var px = image.argb
        repeat(quarters) {
            val out = IntArray(w * h)
            // Clockwise: the source pixel (x, y) lands at (h - 1 - y, x) in a picture h wide.
            for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = px[y * w + x]
            px = out
            val t = w
            w = h
            h = t
        }
        return PixelImage(w, h, px)
    }

    @Test
    fun a_page_upside_down_or_on_its_side_is_read_the_right_way_round_and_says_how_it_was_turned() {
        // The 2026-10-31 device pass: an upside-down worksheet was read as "¿snonuquco pasand o" (A3-001, round 3).
        val page = pages().first { it.file == "prose_georgia.png" }
        val png = ImageIO.read(File("src/test/resources/ocr/${page.file}"))
        val pixels = IntArray(png.width * png.height)
        png.getRGB(0, 0, png.width, png.height, pixels, 0, png.width)
        val upright = PixelImage(png.width, png.height, pixels)
        val reader = pipeline()
        val failures = mutableListOf<String>()
        for (quarters in 1..3) {
            val result = reader.recognise(turned(upright, quarters), page.file, "en", "paddleocr", "test")
            val error = cer(page, result)
            println("TURNED ${quarters * 90}: CER ${"%.4f".format(error)}, text turn ${result.textTurn}")
            if (error > CLEAN_LIMIT) failures += "${quarters * 90}: CER ${"%.3f".format(error)}"
            if (result.textTurn != quarters * 90) failures += "${quarters * 90}: text turn ${result.textTurn}"
        }
        assertThat(failures).isEmpty()
    }

    @Test
    fun an_upright_page_says_it_is_upright() {
        val page = pages().first { it.file == "two_columns.png" }
        assertThat(read(page).textTurn).isEqualTo(0)
    }

    @Test
    fun the_dictionary_matches_the_models_output() {
        val dictionary = dictionary()
        val session = runtime.session(PaddleRecognizer.RECOGNISER_SPEC, { file(PaddleRecognizer.RECOGNISER_PATH) })
        val classes = session.outputInfo.values.first().info.let { (it as ai.onnxruntime.TensorInfo).shape.last() }

        // The blank, every dictionary line, and the space.
        assertThat(classes).isEqualTo(dictionary.size + 2L)
    }

    companion object {
        // Set a little above what the engine measured on its first run over these pages (see the test's KDoc).
        const val CLEAN_LIMIT = 0.03
        const val PHOTO_LIMIT = 0.06
        const val SMALL_LIMIT = 0.08

        /** How much worse a page may read in bands than whole: less than one character in a few hundred. */
        const val BANDS_MARGIN = 0.003

        /** How much worse than the standard reading the Lite tier's mean character error rate may be. */
        const val LITE_MEAN_MARGIN = 0.01

        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
