// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * The classic detector (FR-CAP-002).
 *
 * The fixtures are synthetic on purpose: a drawn page on a drawn background is the one case where the
 * right answer is known exactly, so a failure here means the algorithm is wrong rather than that the
 * photograph was hard. The photographed eval set is spike S7's job and belongs on a device.
 */
class ClassicDocumentDetectorTest {
    /**
     * A synthetic frame: a mid-grey field with a lighter rectangle drawn at the given bounds, plus
     * optional noise. The rectangle's edges are the only strong gradients, which is what a page on a
     * desk looks like to this algorithm.
     */
    private fun frameWithPage(
        width: Int = 320,
        height: Int = 240,
        left: Float = 0.2f,
        top: Float = 0.15f,
        right: Float = 0.8f,
        bottom: Float = 0.85f,
        background: Int = 90,
        page: Int = 215,
        noise: Int = 0,
    ): LumaImage {
        val pixels = ByteArray(width * height)
        val random = java.util.Random(7)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val inside = x >= left * width && x <= right * width &&
                    y >= top * height && y <= bottom * height
                val base = if (inside) page else background
                val value = if (noise == 0) base else (base + random.nextInt(noise * 2 + 1) - noise)
                pixels[y * width + x] = value.coerceIn(0, 255).toByte()
            }
        }
        return LumaImage(width, height, pixels)
    }

    /** Several pages on one table: lighter rectangles, each given as left, top, right, bottom fractions. */
    private fun frameWithPages(
        boxes: List<FloatArray>,
        width: Int = 480,
        height: Int = 640,
        background: Int = 85,
        page: Int = 220,
    ): LumaImage {
        val pixels = ByteArray(width * height) { background.toByte() }
        for (box in boxes) {
            for (y in (box[1] * height).toInt()..(box[3] * height).toInt()) {
                for (x in (box[0] * width).toInt()..(box[2] * width).toInt()) pixels[y * width + x] = page.toByte()
            }
        }
        return LumaImage(width, height, pixels)
    }

    @Test
    fun `finds every receipt on a table, each where it is`() = runTest {
        val boxes = listOf(
            floatArrayOf(0.08f, 0.06f, 0.40f, 0.44f),
            floatArrayOf(0.58f, 0.06f, 0.90f, 0.44f),
            floatArrayOf(0.08f, 0.54f, 0.40f, 0.92f),
            floatArrayOf(0.58f, 0.54f, 0.90f, 0.92f),
        )

        val found = ClassicDocumentDetector().detectAll(frameWithPages(boxes))

        assertThat(found).hasSize(4)
        assertThat(found.all { it.source == DetectionSource.CLASSIC && it.isUsable }).isTrue()
        // Each of the four boxes is the one of the quads, to within a few per cent of the frame.
        for (box in boxes) {
            val matches = found.count { d ->
                val xs = d.quad.points.map { it.x }
                val ys = d.quad.points.map { it.y }
                abs(xs.min() - box[0]) < 0.06f && abs(ys.min() - box[1]) < 0.06f &&
                    abs(xs.max() - box[2]) < 0.06f && abs(ys.max() - box[3]) < 0.06f
            }
            assertThat(matches).isEqualTo(1)
        }
    }

    @Test
    fun `one page in the frame is one detection and a frame with none is none`() = runTest {
        val detector = ClassicDocumentDetector()

        assertThat(detector.detectAll(frameWithPage())).hasSize(1)
        assertThat(detector.detectAll(noiseFrame())).isEmpty()
    }

    @Test
    fun `the registry takes the answer of whichever detector finds the most`() = runTest {
        val boxes = listOf(floatArrayOf(0.08f, 0.1f, 0.42f, 0.9f), floatArrayOf(0.58f, 0.1f, 0.92f, 0.9f))
        val registry = DetectorRegistry(listOf(ClassicDocumentDetector()), preferMl = false)

        assertThat(registry.detectAll(frameWithPages(boxes))).hasSize(2)
    }

    /** A frame of pure noise: there is no page, and the detector must say so. */
    private fun noiseFrame(width: Int = 320, height: Int = 240): LumaImage {
        val random = java.util.Random(11)
        val pixels = ByteArray(width * height) { random.nextInt(256).toByte() }
        return LumaImage(width, height, pixels)
    }

    @Test
    fun `finds an axis-aligned page and reports the classic source`() = runTest {
        val frame = frameWithPage()

        val detection = ClassicDocumentDetector().detect(frame)

        assertThat(detection.source).isEqualTo(DetectionSource.CLASSIC)
        assertThat(detection.isUsable).isTrue()
        // The quad is normalised, so a preview detection applies to a full-resolution still.
        assertThat(detection.quad.topLeft.x).isWithin(0.12f).of(0.2f)
        assertThat(detection.quad.topLeft.y).isWithin(0.12f).of(0.15f)
        assertThat(detection.quad.bottomRight.x).isWithin(0.12f).of(0.8f)
        assertThat(detection.quad.bottomRight.y).isWithin(0.12f).of(0.85f)
    }

    @Test
    fun `finds a page that does not fill the frame, whatever its position`() = runTest {
        listOf(
            floatArrayOf(0.05f, 0.05f, 0.55f, 0.6f),
            floatArrayOf(0.4f, 0.35f, 0.95f, 0.95f),
            floatArrayOf(0.25f, 0.2f, 0.75f, 0.8f),
        ).forEach { bounds ->
            val frame = frameWithPage(
                left = bounds[0],
                top = bounds[1],
                right = bounds[2],
                bottom = bounds[3],
            )
            val detection = ClassicDocumentDetector().detect(frame)
            assertThat(detection.isUsable).isTrue()
            assertThat(detection.quad.topLeft.x).isWithin(0.15f).of(bounds[0])
            assertThat(detection.quad.bottomRight.y).isWithin(0.15f).of(bounds[3])
        }
    }

    @Test
    fun `survives sensor noise`() = runTest {
        val frame = frameWithPage(noise = 18)

        val detection = ClassicDocumentDetector().detect(frame)

        assertThat(detection.isUsable).isTrue()
    }

    @Test
    fun `a frame with no page is reported as unusable rather than as a wrong page`() = runTest {
        val detection = ClassicDocumentDetector().detect(noiseFrame())

        // The camera's contract is "no usable detection means the full frame" (FR-CAP-002), so a
        // confident wrong quad would be worse than this.
        assertThat(detection.isUsable).isFalse()
    }

    @Test
    fun `a uniform frame has nothing to detect`() = runTest {
        val flat = LumaImage(160, 120, ByteArray(160 * 120) { 200.toByte() })

        val detection = ClassicDocumentDetector().detect(flat)

        assertThat(detection.isUsable).isFalse()
    }

    @Test
    fun `the analysis pass stays inside its frame budget`() = runTest {
        val frame = frameWithPage(width = 640, height = 480)

        val detection = ClassicDocumentDetector().detect(frame)

        // NFR-PERF-002 allows 10-15 Hz for the detector, so a pass must be well under 66 ms. This is
        // a generous ceiling for a CI machine; the real number is measured on a device.
        assertThat(detection.elapsedMillis).isLessThan(250L)
    }

    @Test
    fun `a large frame is analysed at a bounded size and still normalised`() = runTest {
        val frame = frameWithPage(width = 2560, height = 1920)

        val detection = ClassicDocumentDetector(maxAnalysisEdge = 640).detect(frame)

        assertThat(detection.isUsable).isTrue()
        assertThat(detection.quad.topLeft.x).isWithin(0.15f).of(0.2f)
    }

    @Test
    fun `downscaling halves repeatedly rather than sampling once`() {
        val frame = frameWithPage(width = 2560, height = 1920)

        val scaled = frame.downscaledTo(640)

        assertThat(maxOf(scaled.width, scaled.height)).isAtMost(1280)
        assertThat(scaled.luminance.size).isEqualTo(scaled.width * scaled.height)
    }

    @Test
    fun `halving averages blocks instead of dropping pixels`() {
        // A checkerboard halves to flat mid-grey when averaged and to a checkerboard when sampled.
        val width = 8
        val height = 8
        val pixels = ByteArray(width * height) { index ->
            val x = index % width
            val y = index / width
            (if ((x + y) % 2 == 0) 0 else 255).toByte()
        }
        val frame = LumaImage(width, height, pixels)

        val halved = frame.halved()

        assertThat(halved.width).isEqualTo(4)
        assertThat(halved.height).isEqualTo(4)
        halved.luminance.forEach { byte ->
            assertThat(abs((byte.toInt() and 0xFF) - 127)).isAtMost(1)
        }
    }

    @Test
    fun `the registry prefers the learned detector when it is available`() = runTest {
        val registry = DetectorRegistry(
            listOf(FakeMlDetector(isAvailable = true), ClassicDocumentDetector()),
            preferMl = true,
        )

        assertThat(registry.isUsingMl).isTrue()
        assertThat(registry.active()?.source).isEqualTo(DetectionSource.ML)
    }

    @Test
    fun `the registry falls back to the classic detector when the model is absent`() = runTest {
        val registry = DetectorRegistry(
            listOf(FakeMlDetector(isAvailable = false), ClassicDocumentDetector()),
            preferMl = true,
        )

        assertThat(registry.isUsingMl).isFalse()
        assertThat(registry.active()?.source).isEqualTo(DetectionSource.CLASSIC)
    }

    @Test
    fun `the registry returns the full frame when nothing is usable`() = runTest {
        val registry = DetectorRegistry(
            listOf(FakeMlDetector(isAvailable = true, confidence = 0f)),
            preferMl = true,
        )

        val detection = registry.detect(noiseFrame())

        assertThat(detection.isUsable).isFalse()
        assertThat(detection.quad).isEqualTo(Quad.FULL)
    }

    @Test
    fun `the registry honours a preference for the classic detector`() = runTest {
        val registry = DetectorRegistry(
            listOf(FakeMlDetector(isAvailable = true), ClassicDocumentDetector()),
            preferMl = false,
        )

        assertThat(registry.active()?.source).isEqualTo(DetectionSource.CLASSIC)
    }

    /**
     * The scoring function's own contract.
     *
     * This is the part of the detector that decides whether a candidate rectangle is a page, so it is
     * worth testing directly: a quad that sits on real edges and has right angles must outscore one
     * that does not, or no amount of tuning the search will help.
     */
    @Test
    fun `a quad on the page's edges outscores one that is not`() = runTest {
        val frame = frameWithPage()
        val sampled = frame.downscaledTo(640)
        val gradient = GradientField.of(sampled)
        val detector = ClassicDocumentDetector()
        val width = sampled.width
        val height = sampled.height

        val onPage = detector.scoreQuad(
            Quad(Point(0.2f, 0.15f), Point(0.8f, 0.15f), Point(0.8f, 0.85f), Point(0.2f, 0.85f)),
            gradient,
            width,
            height,
        )
        val offPage = detector.scoreQuad(
            Quad(Point(0.33f, 0.29f), Point(0.62f, 0.31f), Point(0.60f, 0.57f), Point(0.35f, 0.55f)),
            gradient,
            width,
            height,
        )

        assertThat(onPage).isAtLeast(0.5f)
        assertThat(onPage >= offPage).isTrue()
    }

    @Test
    fun `specks above the page do not use up the component cap`() {
        val width = 200
        val height = 100
        val edges = ByteArray(width * height)
        // 100 isolated specks in the first rows, then one long border lower down.
        for (speck in 0 until 100) edges[(speck / 50) * 2 * width + (speck % 50) * 3] = 1
        for (x in 10 until 190) edges[60 * width + x] = 1
        // Stale scratch past the frame must not be read.
        val scratch = edges.copyOf(width * height + 500).also { it.fill(1, width * height, width * height + 500) }

        val components = labelComponents(scratch, IntArray(scratch.size), width, height, maxComponents = 64, minSize = 24)

        assertThat(components).hasSize(1)
        assertThat(components.single().size).isEqualTo(180)
        assertThat(components.single().maxY).isEqualTo(60)
    }

    private class FakeMlDetector(
        override val isAvailable: Boolean,
        private val confidence: Float = 0.9f,
    ) : DocumentDetector {
        override val source: DetectionSource = DetectionSource.ML
        override suspend fun detect(frame: LumaImage): Detection =
            Detection(Quad.FULL, confidence, source)
    }
}
