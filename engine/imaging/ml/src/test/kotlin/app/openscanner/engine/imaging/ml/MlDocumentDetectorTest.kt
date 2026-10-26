// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.EngineMemory
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import javax.imageio.ImageIO
import kotlin.math.hypot

/**
 * The learned page detector against the shipped model, on the host (M1 1.3-08, 1.3-12, decision D7).
 *
 * Nothing about the model is replaced: the `.onnx` read here is the file in the module's assets, the one that
 * goes into the APK, and it runs on ONNX Runtime's desktop build, which executes the same graph as the Android
 * one. The fixtures are held-out frames from `tools/train/detector/make_eval.py`; training never saw their seeds.
 *
 * This is a regression gate over a small committed sample, not the 95 % acceptance measurement: that needs the
 * photographed corpus, and `docs/models.md` says honestly which numbers come from where.
 */
class MlDocumentDetectorTest {
    private val modelFile = File("src/main/assets/${PageCornerModel.ASSET_PATH}")
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private class Fixture(val name: String, val frame: LumaImage, val present: Boolean, val corners: FloatArray)

    private fun fixtures(): List<Fixture> {
        val dir = File("src/test/resources/detector")
        return File(dir, "labels.csv").readLines().drop(1).map { line ->
            val cells = line.split(',')
            val image = ImageIO.read(File(dir, cells[0]))
            val pixels = ByteArray(image.width * image.height)
            for (y in 0 until image.height) {
                for (x in 0 until image.width) pixels[y * image.width + x] = (image.raster.getSample(x, y, 0)).toByte()
            }
            Fixture(
                name = cells[0],
                frame = LumaImage(image.width, image.height, pixels),
                present = cells[1] == "1",
                corners = FloatArray(8) { cells[2 + it].toFloat() },
            )
        }
    }

    private fun detector(onUnavailable: (String) -> Unit = {}) =
        MlDocumentDetector(runtime, { modelFile.readBytes() }, onUnavailable = onUnavailable)

    /** The worst corner's distance from the label, as a fraction of the frame's longer side. */
    private fun cornerError(quad: Quad, label: FloatArray, frame: LumaImage): Float {
        val longest = maxOf(frame.width, frame.height).toFloat()
        return quad.points.withIndex().maxOf { (i, p) ->
            hypot((p.x - label[2 * i]) * frame.width, (p.y - label[2 * i + 1]) * frame.height) / longest
        }
    }

    @Test
    fun the_shipped_model_is_the_one_the_register_names() {
        assertThat(modelFile.isFile).isTrue()
        // The same check the app makes before opening a session: the constant and the file must agree.
        PageCornerModel.SPEC.verified(modelFile.readBytes())
    }

    @Test
    fun held_out_pages_are_found_and_empty_frames_are_not() {
        val detector = detector()
        var present = 0
        var found = 0
        var empty = 0
        var falseAlarms = 0
        val errors = mutableListOf<Float>()
        val report = StringBuilder("file,present,confidence,cornerErrorOfLongSide,elapsedMs\n")
        fixtures().forEach { fixture ->
            val result = detector.detectBlocking(fixture.frame)
            val error = if (fixture.present) cornerError(result.quad, fixture.corners, fixture.frame) else Float.NaN
            report.append("${fixture.name},${fixture.present},${result.confidence},$error,${result.elapsedMillis}\n")
            if (fixture.present) {
                present++
                errors += error
                if (result.isUsable && error <= CORNER_TOLERANCE) found++
            } else {
                empty++
                if (result.isUsable) falseAlarms++
            }
        }
        File("build/eval").apply { mkdirs() }.resolve("detection.csv").writeText(report.toString())
        val rate = found.toFloat() / present
        assertThat(detector.isAvailable).isTrue()
        assertThat(present).isAtLeast(30)
        assertThat(rate).isAtLeast(MIN_DETECTION_RATE)
        assertThat(falseAlarms.toFloat() / empty.coerceAtLeast(1)).isAtMost(MAX_FALSE_ALARM_RATE)
        assertThat(errors.sorted()[errors.size / 2]).isLessThan(0.015f)
    }

    @Test
    fun a_frame_at_another_size_gives_the_same_answer_as_its_original() {
        // The resize is the app's own code, so a camera frame and its 2x enlargement must agree.
        val detector = detector()
        val fixture = fixtures().first { it.present }
        val big = LumaImage(
            fixture.frame.width * 2,
            fixture.frame.height * 2,
            ByteArray(fixture.frame.width * fixture.frame.height * 4) {
                val x = (it % (fixture.frame.width * 2)) / 2
                val y = (it / (fixture.frame.width * 2)) / 2
                fixture.frame.luminance[y * fixture.frame.width + x]
            },
        )
        val a = detector.detectBlocking(fixture.frame).quad.points
        val b = detector.detectBlocking(big).quad.points
        a.zip(b).forEach { (p, q) ->
            assertThat(hypot(p.x - q.x, p.y - q.y)).isLessThan(0.02f)
        }
    }

    @Test
    fun a_corrupt_model_degrades_instead_of_crashing_and_says_why_once() {
        val reasons = mutableListOf<String>()
        val broken = MlDocumentDetector(
            runtime,
            { ByteArray(1024) { 7 } },
            spec = ModelSpec(PageCornerModel.SPEC.id, PageCornerModel.SPEC.sha256),
            onUnavailable = { reasons += it },
        )
        val frame = LumaImage(64, 48, ByteArray(64 * 48))
        val result = broken.detectBlocking(frame)
        assertThat(result.isUsable).isFalse()
        assertThat(result.source).isEqualTo(DetectionSource.ML)
        assertThat(broken.isAvailable).isFalse()
        assertThat(reasons).hasSize(1)
        assertThat(reasons.single()).contains(ModelIntegrityException::class.java.simpleName)
        broken.detectBlocking(frame)
        assertThat(reasons).hasSize(1)
    }

    @Test
    fun one_failed_run_does_not_disable_the_detector() {
        var reads = 0
        val reasons = mutableListOf<String>()
        val flaky = MlDocumentDetector(
            runtime,
            { if (reads++ == 0) throw java.io.IOException("busy") else modelFile.readBytes() },
            onUnavailable = { reasons += it },
        )
        val frame = fixtures().first { it.present }.frame
        assertThat(flaky.detectBlocking(frame).isUsable).isFalse()
        assertThat(flaky.isAvailable).isTrue()
        assertThat(reasons).isEmpty()
        flaky.detectBlocking(frame)
        assertThat(flaky.isAvailable).isTrue()
    }

    @Test
    fun a_memory_trim_that_closes_the_session_does_not_disable_the_detector() {
        val detector = detector()
        val fixture = fixtures().first { it.present }
        detector.detectBlocking(fixture.frame)
        // The trim closes every session; the next frame reopens the model rather than treating the closed one as broken.
        runtime.release(EngineMemory.TRIM_UI_HIDDEN)
        assertThat(runtime.openSessions).isEqualTo(1)
        runtime.release(EngineMemory.TRIM_CRITICAL)
        assertThat(runtime.openSessions).isEqualTo(0)
        detector.detectBlocking(fixture.frame)
        assertThat(detector.isAvailable).isTrue()
        assertThat(runtime.openSessions).isEqualTo(1)
    }

    @Test
    fun the_shrink_is_the_box_average_the_network_was_trained_with() {
        // A 4x4 frame shrunk to 192x192 repeats each pixel, and 128 normalises to about zero.
        val frame = LumaImage(2, 2, byteArrayOf(0, 255.toByte(), 255.toByte(), 0))
        val out = FloatBuffer.allocate(MlDocumentDetector.SIZE * MlDocumentDetector.SIZE)
        MlDocumentDetector.shrinkInto(frame, out)
        assertThat(out.get(0)).isWithin(1e-5f).of(-1f)
        assertThat(out.get(MlDocumentDetector.SIZE - 1)).isWithin(1e-5f).of(1f)
        assertThat(out.get(MlDocumentDetector.SIZE * (MlDocumentDetector.SIZE - 1))).isWithin(1e-5f).of(1f)
    }

    @Test
    fun an_answer_that_is_not_a_plausible_page_has_no_confidence() {
        val bowtie = floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f, 0.9f, 0.1f, 0.1f, 0.9f)
        assertThat(MlDocumentDetector.interpret(bowtie, 8f, 1).confidence).isEqualTo(0f)
        val sliver = floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.2f, 0.12f, 0.1f, 0.12f)
        assertThat(MlDocumentDetector.interpret(sliver, 8f, 1).confidence).isEqualTo(0f)
        val page = floatArrayOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f)
        assertThat(MlDocumentDetector.interpret(page, 3f, 1).confidence).isGreaterThan(0.9f)
        assertThat(MlDocumentDetector.interpret(page, -3f, 1).isUsable).isFalse()
    }

    @Test
    fun convexity_rejects_a_folded_outline_and_accepts_a_tilted_page() {
        fun q(vararg c: Float) = Quad(Point(c[0], c[1]), Point(c[2], c[3]), Point(c[4], c[5]), Point(c[6], c[7]))
        assertThat(MlDocumentDetector.isConvex(q(0.1f, 0.2f, 0.8f, 0.1f, 0.9f, 0.8f, 0.2f, 0.9f))).isTrue()
        assertThat(MlDocumentDetector.isConvex(q(0.1f, 0.1f, 0.9f, 0.9f, 0.9f, 0.1f, 0.1f, 0.9f))).isFalse()
    }

    private companion object {
        /**
         * 3 % of the frame's longer side, for the worst of the four corners: a corner this close is one the review
         * screen's loupe and snapping finish in a single drag. This is a regression gate over 36 committed frames, set
         * below what the 4,000-frame measurement gives (`docs/models.md`) so that a sample this small does not make
         * the build flaky; it fails when the model, the resize or the interpretation is broken, not when it is merely
         * unlucky.
         */
        const val CORNER_TOLERANCE = 0.03f
        const val MIN_DETECTION_RATE = 0.75f
        const val MAX_FALSE_ALARM_RATE = 0.2f
    }
}
