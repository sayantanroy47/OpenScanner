// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.PageGrading
import app.openscanner.engine.ocr.QualityGrade
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.random.Random

/**
 * The page grade against the character error rate (M1 1.21-01 eval), and the alternatives and region reads of 1.21-02, with the
 * real models over the rendered fixture pages degraded in known ways.
 *
 * A page is read clean and again blurred by 1 to 4 pixels, with noise, and with its contrast cut. Each read has a character
 * error rate against the known text and a grade made from what the recogniser said about it. The eval is that **the grade orders
 * the reads the way the error rate does** (Spearman rank correlation between the score and the error, strongly negative), that
 * the clean pages grade A or B and the worst reads grade C or D. They are rendered pages with synthetic damage, not photographs.
 */
class PageQualityEvalTest {
    private fun file(path: String) = File("src/main/assets/$path").readBytes()

    private fun pipeline(): PaddlePipeline {
        val dictionary = String(file(PaddleRecognizer.DICTIONARY_PATH), Charsets.UTF_8).lines()
            .filter { it.isNotEmpty() }
        return PaddlePipeline(
            DbDetector(runtime, { file(PaddleRecognizer.DETECTOR_PATH) }, PaddleRecognizer.DETECTOR_SPEC),
            CtcRecogniser(
                runtime,
                { file(PaddleRecognizer.RECOGNISER_PATH) },
                PaddleRecognizer.RECOGNISER_SPEC,
                dictionary,
            ),
        )
    }

    private class Fixture(val file: String, val lines: List<String>)

    private fun fixtures(): List<Fixture> {
        val text = File("src/test/resources/ocr/manifest.json").readText(Charsets.UTF_8)
        return Json.parseToJsonElement(text).jsonArray.map { element ->
            val entry = element.jsonObject
            Fixture(
                entry.getValue("file").jsonPrimitive.content,
                entry.getValue("lines").jsonArray.map { it.jsonPrimitive.content },
            )
        }
    }

    private fun load(name: String): PixelImage {
        val png = ImageIO.read(File("src/test/resources/ocr/$name"))
        val pixels = IntArray(png.width * png.height)
        png.getRGB(0, 0, png.width, png.height, pixels, 0, png.width)
        return PixelImage(png.width, png.height, pixels)
    }

    /** The picture blurred by a box of radius [r] in both directions. */
    private fun blur(image: PixelImage, r: Int): PixelImage {
        if (r == 0) return image
        val w = image.width
        val h = image.height
        fun pass(source: IntArray, horizontal: Boolean): IntArray {
            val out = IntArray(source.size)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var red = 0
                    var green = 0
                    var blue = 0
                    var n = 0
                    for (d in -r..r) {
                        val sx = if (horizontal) (x + d).coerceIn(0, w - 1) else x
                        val sy = if (horizontal) y else (y + d).coerceIn(0, h - 1)
                        val p = source[sy * w + sx]
                        red += (p shr 16) and 0xFF
                        green += (p shr 8) and 0xFF
                        blue += p and 0xFF
                        n++
                    }
                    out[y * w + x] = (0xFF shl 24) or ((red / n) shl 16) or ((green / n) shl 8) or (blue / n)
                }
            }
            return out
        }
        return PixelImage(w, h, pass(pass(image.argb, true), false))
    }

    private fun noisy(image: PixelImage, amplitude: Int, seed: Int): PixelImage {
        val random = Random(seed)
        val out = IntArray(image.argb.size) { i ->
            val p = image.argb[i]
            val n = random.nextInt(-amplitude, amplitude + 1)
            fun c(v: Int) = (v + n).coerceIn(0, 255)
            (0xFF shl 24) or (c((p shr 16) and 0xFF) shl 16) or (c((p shr 8) and 0xFF) shl 8) or c(p and 0xFF)
        }
        return PixelImage(image.width, image.height, out)
    }

    /** The picture with its contrast scaled towards mid-grey by [keep] (1 = unchanged). */
    private fun flattened(image: PixelImage, keep: Float): PixelImage {
        val out = IntArray(image.argb.size) { i ->
            val p = image.argb[i]
            fun c(v: Int) = (128 + (v - 128) * keep).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (c((p shr 16) and 0xFF) shl 16) or (c((p shr 8) and 0xFF) shl 8) or c(p and 0xFF)
        }
        return PixelImage(image.width, image.height, out)
    }

    private fun normalised(text: String) = text.replace(Regex("\\s+"), " ").trim()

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

    private fun cer(fixture: Fixture, result: OcrPageResult): Double {
        val expected = normalised(fixture.lines.joinToString(" "))
        val actual = normalised(result.text.replace('\n', ' '))
        return distance(expected, actual).toDouble() / expected.length
    }

    /** Spearman's rank correlation of two series (ties share their mean rank). */
    private fun spearman(a: List<Double>, b: List<Double>): Double {
        fun ranks(values: List<Double>): List<Double> {
            val order = values.indices.sortedBy { values[it] }
            val rank = DoubleArray(values.size)
            var i = 0
            while (i < order.size) {
                var j = i
                while (j + 1 < order.size && values[order[j + 1]] == values[order[i]]) j++
                val mean = (i + j) / 2.0 + 1
                for (k in i..j) rank[order[k]] = mean
                i = j + 1
            }
            return rank.toList()
        }
        val ra = ranks(a)
        val rb = ranks(b)
        val ma = ra.average()
        val mb = rb.average()
        val cov = ra.indices.sumOf { (ra[it] - ma) * (rb[it] - mb) }
        val va = ra.sumOf { (it - ma) * (it - ma) }
        val vb = rb.sumOf { (it - mb) * (it - mb) }
        return cov / kotlin.math.sqrt(va * vb)
    }

    private class Read(
        val name: String,
        val error: Double,
        val score: Float,
        val grade: QualityGrade,
        val clean: Boolean,
    )

    @Test
    fun the_grade_orders_degraded_reads_the_way_the_error_rate_does() {
        val reads = ArrayList<Read>()
        val pipeline = pipeline()
        val wanted = setOf("prose_georgia.png", "european_calibri.png", "small_print.png")
        val pages = fixtures().filter { it.file in wanted }
        for (fixture in pages) {
            val page = load(fixture.file)
            val variants = listOf(
                "clean" to page,
                "blur1" to blur(page, 1),
                "blur2" to blur(page, 2),
                "blur3" to blur(page, 3),
                "blur4" to blur(page, 4),
                "blur5" to blur(page, 5),
                "blur7" to blur(page, 7),
                "noise" to noisy(page, 90, 1),
                "noise170" to noisy(page, 170, 3),
                "faint" to flattened(page, 0.22f),
                "faint10" to flattened(noisy(page, 25, 5), 0.1f),
                "blur2+noise" to noisy(blur(page, 2), 60, 2),
                "blur3+noise" to noisy(blur(page, 3), 100, 4),
            )
            for ((label, image) in variants) {
                val result = pipeline.recognise(image, fixture.file, "en", "paddleocr", "test")
                val report = PageGrading.assess(result)
                val error = if (result.isEmpty) 1.0 else cer(fixture, result)
                val score = report?.score ?: 0f
                val grade = report?.grade ?: QualityGrade.D
                fun f(value: Float?) = value?.let { "%.3f".format(it) }
                println(
                    "QUALITY ${fixture.file} $label: cer=${"%.3f".format(error)} score=${f(score)} grade=$grade " +
                        "conf=${f(report?.confidence)} unsure=${f(report?.uncertainShare)} sharp=${f(report?.sharpness)}",
                )
                reads += Read("${fixture.file}/$label", error, score, grade, clean = label == "clean")
            }
        }

        val rho = spearman(reads.map { it.error }, reads.map { it.score.toDouble() })
        println("QUALITY spearman(error, score) = ${"%.3f".format(rho)} over ${reads.size} reads")
        assertThat(rho).isLessThan(-0.75)
        reads.filter { it.clean }.forEach { assertThat(it.grade).isIn(listOf(QualityGrade.A, QualityGrade.B)) }
        // What reads worst is graded as such: every read with a large error is a C or a D.
        reads.filter { it.error > 0.25 }.forEach { assertThat(it.grade).isIn(listOf(QualityGrade.C, QualityGrade.D)) }
    }

    @Test
    fun a_doubtful_word_carries_alternatives_and_a_sure_one_does_not() {
        val pipeline = pipeline()
        val results = listOf(
            pipeline.recognise(blur(load("small_print.png"), 4), "p", "en", "paddleocr", "test"),
            pipeline.recognise(blur(load("european_calibri.png"), 5), "p", "en", "paddleocr", "test"),
        )
        val result = results.first().copy(lines = results.flatMap { it.lines })

        val doubtful = result.words.filter { it.confidence < 0.9f }
        val with = doubtful.count { it.alternatives.isNotEmpty() }
        println("ALTERNATIVES doubtful=${doubtful.size} withAlternatives=$with")
        assertThat(doubtful).isNotEmpty()
        assertThat(doubtful.count { it.alternatives.isNotEmpty() }).isGreaterThan(0)
        result.words.filter { it.confidence >= 0.97f }.forEach { assertThat(it.alternatives).isEmpty() }
        result.words.forEach { word -> assertThat(word.alternatives).doesNotContain(word.text) }
    }

    @Test
    fun a_region_of_a_page_is_read_alone_and_its_words_keep_their_place_on_the_page() {
        val image = load("prose_georgia.png")
        val whole = pipeline().recognise(image, "p", "en", "paddleocr", "test")
        val target = whole.lines[2].words[3]
        val box = target.bounds
        val pad = 0.004f
        val region = OcrRegion(box[0] - pad, box[1] - pad, box[2] + pad, box[3] + pad)

        val read = pipeline().recogniseRegion(image, region, "p", "en", "paddleocr", "test")

        println("REGION wanted='${target.text}' read='${read.text}'")
        assertThat(read.words).isNotEmpty()
        assertThat(read.text.replace(" ", "")).contains(target.text.trim { !it.isLetterOrDigit() })
        read.words.forEach { word ->
            val b = word.bounds
            assertThat(abs(b[0] - box[0])).isLessThan(0.02f)
            assertThat(abs(b[1] - box[1])).isLessThan(0.02f)
        }
    }

    companion object {
        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
