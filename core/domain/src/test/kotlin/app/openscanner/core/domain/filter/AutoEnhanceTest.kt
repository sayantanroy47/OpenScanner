// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.filter

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.engine.imaging.FilterOp
import app.openscanner.engine.imaging.FilterPlan
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

/**
 * Automatic enhancement and the filter registry (FR-EDT-004, FR-EDT-005).
 *
 * The enhancement rules are tested against synthetic histograms rather than images, because that is the
 * level the rules are written at: "a dark page gets brightness" is a claim about statistics, and
 * asserting it through a decoded bitmap would test the decoder as much as the rule.
 */
class AutoEnhanceTest {
    /** Builds a plane whose luminance follows [curve], so a histogram is exact by construction. */
    private fun planeOf(width: Int, height: Int, curve: (Int) -> Int): ByteArray =
        ByteArray(width * height) { index -> curve(index).coerceIn(0, 255).toByte() }

    /**
     * A page as a real scan looks: mostly paper at [paper], with [inkFraction] of it at [ink].
     *
     * The dithering between the two values is what makes the percentiles meaningful; a perfectly flat
     * image has degenerate p05 and p95.
     */
    private fun page(
        width: Int = 200,
        height: Int = 200,
        paper: Int = 230,
        ink: Int = 40,
        inkFraction: Float = 0.08f,
        noise: Int = 4,
    ): ByteArray {
        val random = java.util.Random(3)
        return planeOf(width, height) { _ ->
            val base = if (random.nextFloat() < inkFraction) ink else paper
            base + random.nextInt(noise * 2 + 1) - noise
        }
    }

    private fun statsOf(pixels: ByteArray, width: Int = 200, height: Int = 200) =
        AutoEnhance.statsOf(width, height, pixels)

    @Test
    fun `a well-exposed page needs no adjustment`() {
        val stats = statsOf(page(paper = 235, ink = 35))

        val adjustments = AutoEnhance.adjustmentsFor(stats)

        assertThat(adjustments.brightness).isEqualTo(0f)
        assertThat(adjustments.contrast).isEqualTo(0f)
        assertThat(adjustments.shadowRemoval).isFalse()
    }

    @Test
    fun `a dark page gets brightness`() {
        // A page shot in a dim room: everything is shifted down, including the paper.
        val dim = statsOf(page(paper = 150, ink = 20))

        val adjustments = AutoEnhance.adjustmentsFor(dim)

        assertThat(adjustments.brightness).isGreaterThan(0f)
        assertThat(adjustments.brightness).isAtMost(0.35f)
    }

    @Test
    fun `a flat page gets contrast`() {
        // Grey text on grey paper: legible to a human, unreadable to OCR.
        val flat = statsOf(page(paper = 175, ink = 130, noise = 3))

        val adjustments = AutoEnhance.adjustmentsFor(flat)

        assertThat(adjustments.contrast).isGreaterThan(0f)
    }

    @Test
    fun `a very flat page also gets detail`() {
        val veryFlat = statsOf(page(paper = 160, ink = 145, noise = 2))

        val adjustments = AutoEnhance.adjustmentsFor(veryFlat)

        assertThat(adjustments.detail).isGreaterThan(0f)
    }

    @Test
    fun `a bright page is not made brighter`() {
        val bright = statsOf(page(paper = 250, ink = 120, noise = 2))

        val adjustments = AutoEnhance.adjustmentsFor(bright)

        // Lifting white paper further only clips it: nothing recovers a blown highlight.
        assertThat(adjustments.brightness).isEqualTo(0f)
    }

    @Test
    fun `a page with no true white gets paper whitening`() {
        // Handwriting on a legal pad: the brightest thing on the page is yellow, not white.
        val yellow = statsOf(page(paper = 150, ink = 60, noise = 5))

        val adjustments = AutoEnhance.adjustmentsFor(yellow)

        assertThat(adjustments.paperWhitening).isTrue()
    }

    @Test
    fun `a page that already has white paper is left alone`() {
        val white = statsOf(page(paper = 245, ink = 40, noise = 3))

        val adjustments = AutoEnhance.adjustmentsFor(white)

        assertThat(adjustments.paperWhitening).isFalse()
    }

    @Test
    fun `a curved page whose ink has lifted gets a shadow pass`() {
        // A book's curve raises the darkest fifth above true black even where there is ink.
        val curved = statsOf(page(paper = 215, ink = 110, inkFraction = 0.12f, noise = 4))

        val adjustments = AutoEnhance.adjustmentsFor(curved)

        assertThat(adjustments.shadowRemoval).isTrue()
    }

    @Test
    fun `a page with genuinely black ink does not get a shadow pass`() {
        val crisp = statsOf(page(paper = 235, ink = 15, noise = 3))

        val adjustments = AutoEnhance.adjustmentsFor(crisp)

        assertThat(adjustments.shadowRemoval).isFalse()
    }

    @Test
    fun `an empty plane does not divide by zero`() {
        val stats = AutoEnhance.statsOf(0, 0, ByteArray(0))

        val adjustments = AutoEnhance.adjustmentsFor(stats)

        assertThat(adjustments.isDefault).isTrue()
    }

    @Test
    fun `statistics of a known plane are exact`() {
        // Half pure black, half pure white: mean 127.5, and both percentiles land on the extremes.
        val half = planeOf(100, 100) { index -> if (index % 100 < 50) 0 else 255 }

        val stats = AutoEnhance.statsOf(100, 100, half)

        assertThat(stats.mean).isWithin(1f).of(127.5f)
        assertThat(stats.contrast).isAtLeast(200f)
        assertThat(stats.inkFraction).isWithin(0.03f).of(0.5f)
        assertThat(stats.paperFraction).isWithin(0.03f).of(0.5f)
    }

    @Test
    fun `a near-binary page is given black and white`() {
        val textOnWhite = statsOf(page(paper = 240, ink = 20, inkFraction = 0.06f, noise = 2))

        val filter = AutoEnhance.filterFor(textOnWhite)

        assertThat(filter).isEqualTo(FilterIds.BLACK_AND_WHITE)
    }

    @Test
    fun `a page with a lot of ink is not thresholded`() {
        // A photograph or a colour diagram on the page: thresholding it would destroy it.
        val heavy = statsOf(page(paper = 240, ink = 20, inkFraction = 0.6f, noise = 2))

        val filter = AutoEnhance.filterFor(heavy)

        assertThat(filter).isNotEqualTo(FilterIds.BLACK_AND_WHITE)
    }

    @Test
    fun `a strip of plain print is treated as a receipt`() {
        val receipt = statsOf(page(paper = 135, ink = 90, noise = 4))

        val filter = AutoEnhance.filterFor(receipt, strip = AutoEnhance.isStrip(80, 300))

        assertThat(filter).isEqualTo(FilterIds.RECEIPT)
    }

    @Test
    fun `a bright receipt is still a receipt`() {
        // Brightness is not the evidence: a receipt is often the brightest thing in the photo.
        val bright = statsOf(page(paper = 235, ink = 60, inkFraction = 0.05f, noise = 3))

        assertThat(AutoEnhance.filterFor(bright, strip = true)).isEqualTo(FilterIds.RECEIPT)
    }

    @Test
    fun `a sheet photographed in a dim room is not treated as a receipt`() {
        // The 2026-10-31 device pass: a flowchart and a conference flyer, dim and flat, came out "Auto (Receipt)".
        val dim = statsOf(page(paper = 135, ink = 90, noise = 4))

        assertThat(AutoEnhance.filterFor(dim, strip = AutoEnhance.isStrip(210, 297))).isEqualTo(FilterIds.MAGIC_COLOR)
        assertThat(AutoEnhance.filterFor(dim)).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `a grey photograph with high contrast is not made black and white`() {
        // Measured on a grey Open Images photograph (R4 F1): near-binary by its histogram, but a tenth of it is dark against its light.
        val photo = AutoEnhance.Stats(
            mean = 205f, p05 = 10f, p95 = 250f, inkFraction = 0.12f, paperFraction = 0.7f, midToneFraction = 0.1f,
            litInk = 0.1f, litMid = 0.09f,
        )
        assertThat(AutoEnhance.filterFor(photo)).isNotEqualTo(FilterIds.BLACK_AND_WHITE)
        assertThat(AutoEnhance.filterFor(photo.copy(litInk = 0.03f))).isEqualTo(FilterIds.BLACK_AND_WHITE)
    }

    @Test
    fun `only a tall strip is a receipt's shape`() {
        assertThat(AutoEnhance.isStrip(80, 300)).isTrue()
        // A wide page (a leaflet, a cheque, two pages side by side) is never a receipt once the page is upright.
        assertThat(AutoEnhance.isStrip(300, 80)).isFalse()
        assertThat(AutoEnhance.isStrip(2506, 1262)).isFalse()
    }

    @Test
    fun `a strip with colour or with a picture is not a receipt`() {
        val plain = statsOf(page(paper = 220, ink = 60, inkFraction = 0.05f, noise = 3))
        // A quarter of the page in the mid-tones: a picture or a tint, which print on a receipt does not have.
        val pictured = statsOf(page(paper = 220, ink = 160, inkFraction = 0.3f, noise = 3))

        assertThat(AutoEnhance.filterFor(plain, colourful = true, strip = true)).isNotEqualTo(FilterIds.RECEIPT)
        assertThat(AutoEnhance.filterFor(pictured, strip = true)).isNotEqualTo(FilterIds.RECEIPT)
    }

    @Test
    fun `a bright flat board with a few strokes is treated as a whiteboard`() {
        // Marker strokes on a bare board: a little ink, nothing between ink and surface.
        val whiteboard = statsOf(page(paper = 220, ink = 90, inkFraction = 0.02f, noise = 3))

        assertThat(AutoEnhance.filterFor(whiteboard)).isEqualTo(FilterIds.WHITEBOARD)
        assertThat(AutoEnhance.filterFor(whiteboard, colourful = false)).isEqualTo(FilterIds.WHITEBOARD)
    }

    @Test
    fun `a bright page of print is not a whiteboard`() {
        // Eight per cent ink is a page of text, not a board with a few strokes: the old rule called it Whiteboard, and four
        // receipts of the labelled set with it.
        val print = statsOf(page(paper = 220, ink = 90, inkFraction = 0.08f, noise = 3))

        assertThat(AutoEnhance.filterFor(print)).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `a bright flat coloured page with a picture is an id card, not a whiteboard`() {
        // A photo-ID lit like a whiteboard: the paper looks would lift and saturate its colour, so the card keeps it.
        val card = statsOf(page(paper = 225, ink = 175, inkFraction = 0.25f, noise = 3))

        assertThat(AutoEnhance.filterFor(card, colourful = true)).isEqualTo(FilterIds.ID_CARD)
        assertThat(AutoEnhance.enhanceFor(card, colourful = true).filterId).isEqualTo(FilterIds.ID_CARD)
        assertThat(AutoEnhance.filterFor(card, colourful = false)).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `the lighting-relative shares ignore exposure`() {
        // The same page, once bright and once in a dim room: the ink share against its own lighting is the same.
        val bright = statsOf(page(paper = 230, ink = 70, inkFraction = 0.05f, noise = 2))
        val dim = statsOf(page(paper = 115, ink = 35, inkFraction = 0.05f, noise = 1))

        assertThat(bright.litInk).isWithin(0.01f).of(0.05f)
        assertThat(dim.litInk).isWithin(0.01f).of(bright.litInk)
        assertThat(bright.litMid).isLessThan(0.02f)
    }

    @Test
    fun `an unmeasured page has no lighting-relative shares that could fire a rule`() {
        val empty = AutoEnhance.statsOf(0, 0, ByteArray(0))

        assertThat(empty.litMid).isEqualTo(1f)
        assertThat(AutoEnhance.filterFor(empty, strip = true)).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `a faint printed page with almost no ink is not a whiteboard`() {
        // A book page photographed in soft light: a few faint strokes on bright paper. Whiteboard's saturation shows their speckle.
        val faint = statsOf(page(paper = 220, ink = 90, inkFraction = 0.004f, noise = 3))

        assertThat(AutoEnhance.filterFor(faint)).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `an ordinary page falls through to magic colour`() {
        val ordinary = statsOf(page(paper = 200, ink = 30, inkFraction = 0.15f, noise = 30))

        val filter = AutoEnhance.filterFor(ordinary)

        assertThat(filter).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `enhancement pairs a filter with the adjustments it needs`() {
        val mixed = statsOf(page(paper = 175, ink = 120, noise = 4))

        val enhancement = AutoEnhance.enhanceFor(mixed)

        assertThat(enhancement.filterId).isNotEmpty()
        assertThat(enhancement.asFilterRef().id).isEqualTo(enhancement.filterId)
        assertThat(enhancement.asFilterRef(strength = 0.5f).strength).isEqualTo(0.5f)
    }

    @Test
    fun `the neutral chroma case is not colourful`() {
        val neutral = ByteArray(1000) { 128.toByte() }

        assertThat(AutoEnhance.isColourful(neutral, neutral, 1000)).isFalse()
    }

    @Test
    fun `a strongly coloured page is colourful`() {
        val u = ByteArray(1000) { 60.toByte() }
        val v = ByteArray(1000) { 200.toByte() }

        assertThat(AutoEnhance.isColourful(u, v, 1000)).isTrue()
    }

    @Test
    fun `a letter with a small coloured stamp is colourful even though the page mean is neutral`() {
        // Two per cent of the page is a red stamp; the rest is neutral paper, as black text on white is.
        val count = 10_000
        val u = ByteArray(count) { index -> (if (index < count * 0.02) 90 else 128).toByte() }
        val v = ByteArray(count) { index -> (if (index < count * 0.02) 230 else 128).toByte() }

        assertThat(AutoEnhance.isColourful(u, v, count)).isTrue()
    }

    @Test
    fun `a faintly warm sheet of paper is not colourful`() {
        // A cream cast of a few levels over the whole page is paper, not a colour the person filed.
        val count = 10_000
        val u = ByteArray(count) { 132.toByte() }
        val v = ByteArray(count) { 136.toByte() }

        assertThat(AutoEnhance.isColourful(u, v, count)).isFalse()
    }

    @Test
    fun `exposure stops are clamped and signed correctly`() {
        val dark = AutoEnhance.Stats(mean = 100f, p05 = 0f, p95 = 255f, inkFraction = 0f, paperFraction = 1f)
        val bright = AutoEnhance.Stats(mean = 250f, p05 = 0f, p95 = 255f, inkFraction = 0f, paperFraction = 1f)

        assertThat(AutoEnhance.exposureStops(dark)).isGreaterThan(0f)
        assertThat(AutoEnhance.exposureStops(bright)).isLessThan(0f)
        assertThat(abs(AutoEnhance.exposureStops(dark))).isAtMost(2f)
    }

    // ------------------------------------------------------------------ registry

    @Test
    fun `the default registry lists every filter of FR-EDT-004`() {
        val registry = FilterRegistry.defaults()

        assertThat(registry.all.map { it.id }).containsExactly(
            FilterIds.ORIGINAL,
            FilterIds.MAGIC_COLOR,
            FilterIds.GRAYSCALE,
            FilterIds.BLACK_AND_WHITE,
            FilterIds.LIGHTEN,
            FilterIds.ECO,
            FilterIds.WHITEBOARD,
            FilterIds.RECEIPT,
            FilterIds.ID_CARD,
        ).inOrder()
    }

    @Test
    fun `an unknown filter id resolves to original rather than failing`() {
        val registry = FilterRegistry.defaults()

        // A recipe written by a newer build names a filter this one has never heard of. Refusing to
        // open the document would be worse than showing it unmodified (ARD 7.3).
        val resolved = registry.resolve(FilterRef(id = "filter_from_the_future"))

        assertThat(resolved.id).isEqualTo(FilterIds.ORIGINAL)
        assertThat(registry.knows("filter_from_the_future")).isFalse()
    }

    @Test
    fun `a known filter id survives resolution`() {
        val registry = FilterRegistry.defaults()

        val resolved = registry.resolve(FilterRef(id = FilterIds.RECEIPT, strength = 0.5f))

        assertThat(resolved.id).isEqualTo(FilterIds.RECEIPT)
        assertThat(resolved.strength).isEqualTo(0.5f)
    }

    @Test
    fun `auto is not a strip filter`() {
        val registry = FilterRegistry.defaults()

        // "Auto" is a per-page decision, not a colour operation: a strip entry that did the same thing
        // to every page would be a lie.
        assertThat(registry.knows(FilterIds.AUTO)).isFalse()
        assertThat(registry.all.map { it.id }).doesNotContain(FilterIds.AUTO)
    }

    @Test
    fun `the automatic default is magic colour`() {
        val registry = FilterRegistry.defaults()

        assertThat(registry.autoDefault().id).isEqualTo(FilterIds.MAGIC_COLOR)
    }

    @Test
    fun `a registry without original is rejected`() {
        val incomplete = listOf(FilterSpec(id = FilterIds.RECEIPT, titleKey = "x"))

        val failure = runCatching { FilterRegistry(incomplete) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a registry with a duplicate id is rejected`() {
        val duplicated = listOf(
            FilterSpec(id = FilterIds.ORIGINAL, titleKey = "a"),
            FilterSpec(id = FilterIds.ORIGINAL, titleKey = "b"),
        )

        val failure = runCatching { FilterRegistry(duplicated) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `the id card filter keeps colour`() {
        val registry = FilterRegistry.defaults()

        val idCard = registry.byId(FilterIds.ID_CARD)

        // A passport's guilloche and a hologram both carry meaning in their colour: the look's own plan white-balances and never
        // desaturates (the look names its steps; it carries no sliders of its own).
        assertThat(idCard.tone).isEqualTo(Tone.ID_CARD)
        val plan = FilterPlan.of(FilterRef(FilterIds.ID_CARD), Adjustments())
        assertThat(plan.filterIsInstance<FilterOp.WhiteBalance>()).isNotEmpty()
        assertThat(plan.filterIsInstance<FilterOp.Saturate>()).isEmpty()
    }

    @Test
    fun `sliders are clamped into range`() {
        val wild = Adjustments(brightness = 9f, contrast = -9f, detail = 5f)

        val clamped = AdjustmentLimits.clamp(wild)

        assertThat(clamped.brightness).isEqualTo(AdjustmentLimits.BRIGHTNESS)
        assertThat(clamped.contrast).isEqualTo(-AdjustmentLimits.CONTRAST)
        assertThat(clamped.detail).isEqualTo(AdjustmentLimits.DETAIL)
    }

    @Test
    fun `quantising a slider makes a drag that returns to its start a no-op`() {
        val value = 0.123456f

        val quantised = AdjustmentLimits.quantise(value)

        assertThat(quantised).isEqualTo(AdjustmentLimits.quantise(value))
        assertThat(abs(quantised - value)).isAtMost(0.01f)
    }
}
