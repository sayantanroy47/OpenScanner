// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

/**
 * How sharp the text in a strip is, measured where the recogniser already has the strip (M1 1.21-01).
 *
 * The recogniser cuts every line out of the page and straightens it to a strip [CtcRecogniser.HEIGHT] pixels tall, so every
 * strip is the same size whatever the type was on the page: a measure taken on it does not depend on how big the writing is or
 * how large the photograph was. The measure is the **steepest edges as a share of the strip's own contrast**: the 95th
 * percentile of how much the grey changes across two neighbouring pixels (either way), divided by the spread between the strip's
 * ink and its paper. A crisp stroke goes from paper to ink within a pixel or two, so the edges are as steep as the contrast allows
 * and the measure is near 1; a stroke that has been blurred spreads the same change over many pixels and the steepest edge is a
 * fraction of it. Dividing by the contrast is what stops a pale page from reading as blurry and a harsh one as sharp.
 *
 * A strip with no real contrast (blank, or nearly) has nothing to measure and returns null.
 */
internal object StripSharpness {
    /**
     * [planes] is the strip as three planes of [height] x [width] values in [-1, 1] (the recogniser's own layout); the three
     * are averaged to a grey.
     */
    fun measure(planes: FloatArray, width: Int, height: Int): Float? {
        if (width < MIN_WIDTH || height < MIN_HEIGHT) return null
        val plane = width * height
        val grey = FloatArray(plane) { (planes[it] + planes[plane + it] + planes[2 * plane + it]) / CHANNELS }

        val levels = IntArray(BINS)
        for (g in grey) levels[bin(g, -1f, 1f)]++
        val low = percentile(levels, plane, LOW) * 2f / BINS - 1f
        val high = percentile(levels, plane, HIGH) * 2f / BINS - 1f
        val contrast = high - low
        if (contrast < MIN_CONTRAST) return null

        val steps = IntArray(BINS)
        var counted = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val across = kotlin.math.abs(grey[row + x + 1] - grey[row + x - 1])
                val down = kotlin.math.abs(grey[row + width + x] - grey[row - width + x])
                steps[bin(maxOf(across, down), 0f, 2f)]++
                counted++
            }
        }
        if (counted == 0) return null
        val steepest = percentile(steps, counted, EDGE_PERCENTILE) * 2f / BINS
        return (steepest / contrast).coerceIn(0f, 1f)
    }

    private fun bin(value: Float, from: Float, to: Float): Int =
        (((value - from) / (to - from)) * BINS).toInt().coerceIn(0, BINS - 1)

    /** The bin edge below which [fraction] of the [total] values lie. */
    private fun percentile(histogram: IntArray, total: Int, fraction: Float): Float {
        val target = total * fraction
        var seen = 0
        for (i in histogram.indices) {
            seen += histogram[i]
            if (seen >= target) return (i + 1).toFloat()
        }
        return BINS.toFloat()
    }

    private const val BINS = 128
    private const val CHANNELS = 3f
    private const val MIN_WIDTH = 16
    private const val MIN_HEIGHT = 8
    private const val MIN_CONTRAST = 0.25f
    private const val LOW = 0.05f
    private const val HIGH = 0.95f
    private const val EDGE_PERCENTILE = 0.95f
}
