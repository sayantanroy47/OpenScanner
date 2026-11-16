// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot

/**
 * Runs the real Kotlin pipeline over a folder of pages and writes what it read as JSON, so an offline Python reference
 * (`tools/ocr`-style scripts kept outside the repository) can be compared with it line by line (round 4, O1).
 *
 * It only runs when `OPENSCANNER_OCR_PARITY_JOB` names a job file; an ordinary test run skips it. The job is
 * `{"set": dir with gt.jsonl and pages, "out": file, "longSide": n, "boxes": optional jsonl of quads to read}`.
 * With `boxes`, the recogniser alone reads the given quads (each turned the way PaddleOCR turns a crop), so the strip
 * cutting can be compared with PaddleOCR's on identical boxes.
 */
class OcrParityHarness {
    private fun asset(path: String) = File("src/main/assets/$path").readBytes()

    @Test
    fun run_parity_job() {
        val jobPath = System.getenv("OPENSCANNER_OCR_PARITY_JOB")
        assumeTrue(jobPath != null && File(jobPath).isFile)
        val job = Json.parseToJsonElement(File(jobPath!!).readText()).jsonObject
        val set = File(job.getValue("set").jsonPrimitive.content)
        val out = File(job.getValue("out").jsonPrimitive.content)
        val longSide = job["longSide"]?.jsonPrimitive?.int ?: DbDetector.DEFAULT_LONG_SIDE
        val boxes = job["boxes"]?.jsonPrimitive?.content?.let { path ->
            File(path).readLines(Charsets.UTF_8).filter { it.isNotBlank() }.associate { line ->
                val row = Json.parseToJsonElement(line).jsonObject
                row.getValue("id").jsonPrimitive.content to row.getValue("lines").jsonArray
            }
        }
        val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)
        val dictionary = String(asset(PaddleRecognizer.DICTIONARY_PATH), Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        val detector = DbDetector(runtime, { asset(PaddleRecognizer.DETECTOR_PATH) }, PaddleRecognizer.DETECTOR_SPEC, longSide = longSide)
        val recogniser = CtcRecogniser(runtime, { asset(PaddleRecognizer.RECOGNISER_PATH) }, PaddleRecognizer.RECOGNISER_SPEC, dictionary)
        val pipeline = PaddlePipeline(detector, recogniser)

        out.parentFile?.mkdirs()
        var total = 0L
        out.bufferedWriter(Charsets.UTF_8).use { writer ->
            File(set, "gt.jsonl").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
                val row = Json.parseToJsonElement(line).jsonObject
                val id = row.getValue("id").jsonPrimitive.content
                val png = ImageIO.read(File(set, row.getValue("file").jsonPrimitive.content))
                val pixels = IntArray(png.width * png.height)
                png.getRGB(0, 0, png.width, png.height, pixels, 0, png.width)
                val image = PixelImage(png.width, png.height, pixels)
                val started = System.nanoTime()
                val lines = if (boxes != null) {
                    readGivenBoxes(recogniser, image, boxes[id] ?: JsonArray(emptyList()))
                } else {
                    readPage(pipeline, image, id)
                }
                val ms = (System.nanoTime() - started) / 1_000_000
                total += ms
                writer.write(
                    buildJsonObject {
                        put("id", id)
                        put("ms", ms)
                        put("lines", lines)
                    }.toString(),
                )
                writer.newLine()
            }
        }
        println("PARITY ${set.name}: $total ms")
        runtime.close()
    }

    /** The whole pipeline; each line's quad is its first word's left edge to its last word's right edge, in pixels. */
    private fun readPage(pipeline: PaddlePipeline, image: PixelImage, id: String): JsonArray {
        val result = pipeline.recognise(image, id, "en", "paddleocr", "parity")
        return buildJsonArray {
            for (line in result.lines) {
                val first = line.words.first().corners
                val last = line.words.last().corners
                val quad = listOf(first[0], last[1], last[2], first[3])
                add(
                    buildJsonObject {
                        put("text", line.text)
                        put("block", line.blockIndex)
                        put("score", line.words.map { it.confidence }.average())
                        put(
                            "poly",
                            buildJsonArray {
                                quad.forEach {
                                    add(
                                        buildJsonArray {
                                            add(JsonPrimitive(it.x * image.width))
                                            add(JsonPrimitive(it.y * image.height))
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }
    }

    /** The recogniser alone over quads given in PaddleOCR's corner order (top-left, top-right, bottom-right, bottom-left). */
    private fun readGivenBoxes(recogniser: CtcRecogniser, image: PixelImage, quads: JsonArray): JsonArray {
        val rects = quads.map { entry ->
            val p = entry.jsonObject.getValue("poly").jsonArray.map { pt ->
                pt.jsonArray.let {
                    Pt(it[0].jsonPrimitive.float, it[1].jsonPrimitive.float)
                }
            }
            rectOf(p)
        }
        val read = if (rects.isEmpty()) emptyList() else recogniser.recognise(image, rects)
        return buildJsonArray {
            quads.forEachIndexed { i, entry ->
                add(
                    buildJsonObject {
                        put("poly", entry.jsonObject.getValue("poly"))
                        put("text", read[i].text)
                        put("score", read[i].confidence)
                    },
                )
            }
        }
    }

    /** A quad as PaddleOCR crops it: along its top edge, unless the crop is at least 1.5 times taller than wide (then turned). */
    private fun rectOf(p: List<Pt>): OrientedRect {
        val cx = p.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = p.sumOf { it.y.toDouble() }.toFloat() / 4f
        val w = hypot(p[1].x - p[0].x, p[1].y - p[0].y).coerceAtLeast(1e-3f)
        val h = hypot(p[3].x - p[0].x, p[3].y - p[0].y).coerceAtLeast(1e-3f)
        val u = Pt((p[1].x - p[0].x) / w, (p[1].y - p[0].y) / w)
        val v = Pt((p[3].x - p[0].x) / h, (p[3].y - p[0].y) / h)
        return if (h / w >= 1.5f) {
            // np.rot90 turns the crop anticlockwise: its new x runs up the old left edge, its new y along the old top edge.
            OrientedRect(Pt(cx, cy), Pt(-v.x, -v.y), u, h / 2f, w / 2f)
        } else {
            OrientedRect(Pt(cx, cy), u, v, w / 2f, h / 2f)
        }
    }
}
