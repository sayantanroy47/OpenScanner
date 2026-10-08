// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad

/**
 * A frame the detector can look at (ARD 8).
 *
 * It is deliberately the smallest possible view of an image - width, height and a grayscale plane -
 * so the detector never depends on a camera type, a bitmap class or a decoder, and can be driven from
 * a test fixture, a JPEG or a CameraX `ImageProxy`'s Y plane without changing.
 *
 * @param luminance one byte per pixel, row-major, `width * height` long. Cameras already deliver Y in
 *   that layout, so a detector can consume the analysis stream without a conversion.
 */
class LumaImage(
    val width: Int,
    val height: Int,
    val luminance: ByteArray,
    /** The pooled buffer this frame's bytes live in, so whoever finishes with it can hand it back. */
    val owner: LumaBuffer? = null,
) {
    init {
        require(luminance.size >= width * height) {
            "A ${width}x$height frame needs ${width * height} bytes, got ${luminance.size}"
        }
    }

    operator fun get(x: Int, y: Int): Int = luminance[y * width + x].toInt() and 0xFF
}

/** What a detector found, with the confidence the pipeline uses to decide whether to trust it. */
data class Detection(
    /**
     * Corners as fractions of the frame, which is what lets a quad found in a preview apply to a
     * full-resolution still (ARD 8).
     */
    val quad: Quad,
    /** 0-1. Below [DETECTION_CONFIDENCE_FLOOR] the pipeline treats the frame as "no page found". */
    val confidence: Float,
    /** Which detector produced it; the diagnostics screen shows this and a test asserts on it. */
    val source: DetectionSource,
    /** How long the pass took, so the frame budget is measurable (NFR-PERF-002). */
    val elapsedMillis: Long = 0,
) {
    val isUsable: Boolean get() = confidence >= DETECTION_CONFIDENCE_FLOOR

    companion object {
        /**
         * The floor below which a detection is treated as "no page". 0.35 is the value the plan's
         * quality gate assumes; Phase 6's eval set is what would move it, and moving it is a
         * one-constant change.
         */
        const val DETECTION_CONFIDENCE_FLOOR = 0.35f

        /** The full frame: what the camera falls back to when nothing was found (FR-CAP-002). */
        fun fullFrame(
            confidence: Float = 0f,
            source: DetectionSource = DetectionSource.FALLBACK,
        ): Detection = Detection(Quad.FULL, confidence, source)
    }
}

/** Which detector produced a result (ARD 8: the learned detector, with the classic one as fallback). */
enum class DetectionSource {
    /** Corner-heatmap + mask model on ONNX Runtime. */
    ML,

    /** Hough lines plus perimeter scoring. */
    CLASSIC,

    /** No page found; the full frame is used. */
    FALLBACK,
}

/**
 * Page detection (ARD 8, FR-CAP-002).
 *
 * Two implementations exist for the two states of the project: [DetectionSource.CLASSIC] ships today,
 * [DetectionSource.ML] arrives with its model in Phase 6. The camera asks the registry for whichever
 * is enabled by the `ml_detection` flag and falls back automatically, so a missing model degrades
 * rather than fails - which is the plan's own cut line for the learned detector.
 */
interface DocumentDetector {
    val source: DetectionSource

    /** True when this detector can run in this build: an ML detector with no model says false. */
    val isAvailable: Boolean get() = true

    /**
     * Finds the page in [frame].
     *
     * Implementations must be fast and allocation-light: this runs at 10-15 Hz on the camera's
     * analysis thread, where a garbage collection pause is a dropped frame (NFR-PERF-002).
     */
    suspend fun detect(frame: LumaImage): Detection
}

/** Chooses between the available detectors (ADR-0014). */
class DetectorRegistry(
    private val detectors: List<DocumentDetector>,
    private val preferMl: Boolean,
) {
    /** The detector to use now, or null when none is available. */
    fun active(): DocumentDetector? {
        val available = detectors.filter { it.isAvailable }
        if (available.isEmpty()) return null
        return available.firstOrNull { it.source == preferredSource() } ?: available.first()
    }

    /**
     * Runs the preferred detector and falls back when it is unavailable or reports nothing usable.
     *
     * The fallback is the important part: FR-CAP-002 says a detection failure means the full frame is
     * used, not that the camera stops working.
     */
    suspend fun detect(frame: LumaImage): Detection {
        val ordered = detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
        ordered.forEach { detector ->
            val result = detector.detect(frame)
            if (result.isUsable) return result
        }
        return Detection.fullFrame(source = preferredSource())
    }

    /** True when the learned detector is the one in use, for the diagnostics screen. */
    val isUsingMl: Boolean
        get() = preferMl && detectors.any { it.isAvailable && it.source == DetectionSource.ML }

    private fun preferredSource(): DetectionSource =
        if (preferMl) DetectionSource.ML else DetectionSource.CLASSIC
}
