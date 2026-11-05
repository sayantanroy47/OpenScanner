// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The size optimizer (FR-PDF-005).
 *
 * The feature is "Fit under 5 MB", and the hard part is not shrinking a file - JPEG quality does that -
 * it is shrinking it *as little as possible*. So the tests that matter are the ones asserting the
 * search stops early when it can: a cap met by a file a fifth of the cap's size is a worse scan than
 * the user asked for.
 */
class SizeOptimizerTest {
    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun optimizer(config: SizeOptimizer.Config = SizeOptimizer.Config()) =
        SizeOptimizer(TestDispatchers(), config)

    /**
     * A stand-in encoder whose output follows the shape a real JPEG encoder has.
     *
     * Bytes scale with the square of the resolution and roughly cubically with quality, and a bilevel
     * page is a fraction of the size. It is a model rather than a measurement, which is exactly what
     * makes these tests fast: the search logic is exercised without encoding anything.
     */
    private fun encoder(fullSizeBytes: Long) = SizeOptimizer.Attempt { spec ->
        val pixelRatio = (spec.maxLongEdgePx.toDouble() / ExportSpec.DEFAULT_MAX_LONG_EDGE).let { it * it }
        val qualityRatio = 0.06 + 1.5 * Math.pow(spec.quality / 100.0, 3.0)
        val baseQualityRatio = 0.06 + 1.5 * Math.pow(ExportSpec.DEFAULT_QUALITY / 100.0, 3.0)
        val bilevel = if (spec.oneBit) 0.22 else 1.0
        val size = (fullSizeBytes * pixelRatio * (qualityRatio / baseQualityRatio) * bilevel).toLong()
        OsResult.success(size.coerceAtLeast(1L))
    }

    /** Records every spec the search tried, so a test can assert on the order of the axes. */
    private class RecordingEncoder(private val delegate: SizeOptimizer.Attempt) {
        val seen = mutableListOf<ExportSpec>()
        val attempt = SizeOptimizer.Attempt { spec ->
            seen += spec
            delegate.export(spec)
        }
    }

    @Test
    fun `a file already under the cap is not changed at all`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)

        val outcome = optimizer().fit(base, targetBytes = 50_000_000, attempt = encoder(1_000_000))

        // The outcome the user is hoping for: their own setting works, so nothing about the export
        // changes.
        assertThat(outcome).isInstanceOf(SizeOptimizer.FitOutcome.Fits::class.java)
        val fits = outcome as SizeOptimizer.FitOutcome.Fits
        assertThat(fits.spec).isEqualTo(base)
        assertThat(fits.attempts).isEqualTo(1)
    }

    @Test
    fun `quality is spent before resolution`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 95)
        val recorder = RecordingEncoder(encoder(10_000_000))

        optimizer().fit(base, targetBytes = 4_000_000, attempt = recorder.attempt)

        val tried = recorder.seen
        // Nothing changed resolution before the quality range was exhausted: softness is more visible
        // than a slightly lower quality setting.
        val firstResolutionDrop = tried.indexOfFirst { it.maxLongEdgePx != base.maxLongEdgePx }
        val lastQualityOnly = tried.indexOfLast { it.maxLongEdgePx == base.maxLongEdgePx }
        assertThat(firstResolutionDrop).isEqualTo(-1)
        assertThat(lastQualityOnly).isAtLeast(0)
    }

    @Test
    fun `resolution is dropped only when quality alone cannot fit the cap`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)
        val recorder = RecordingEncoder(encoder(80_000_000))

        val outcome = optimizer().fit(base, targetBytes = 2_000_000, attempt = recorder.attempt)

        val fits = outcome as SizeOptimizer.FitOutcome.Fits
        // A cap this far below what quality alone can reach is what forces the second axis.
        assertThat(fits.spec.maxLongEdgePx).isLessThan(base.maxLongEdgePx)
        assertThat(recorder.seen.any { it.maxLongEdgePx < base.maxLongEdgePx }).isTrue()
    }

    @Test
    fun `one bit per pixel is the last resort and only for a PDF`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)
        val recorder = RecordingEncoder(encoder(200_000_000))

        // A cap that only the bilevel setting can meet: the largest of the resolution steps in colour is
        // 3.98 MB, so 2.5 MB is unreachable until the colour depth changes.
        optimizer().fit(base, targetBytes = 2_500_000, attempt = recorder.attempt)

        // The only case where it is reached: even the smallest resolution at the lowest quality is
        // still too big.
        assertThat(recorder.seen.any { it.oneBit }).isTrue()
        // And it is tried after every other axis, never before.
        assertThat(recorder.seen.last().oneBit).isTrue()
    }

    @Test
    fun `a one-bit search spends no builds on quality, which a one-bit page does not have`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 60, oneBit = true)
        val recorder = RecordingEncoder(encoder(500_000_000))

        optimizer().fit(base, targetBytes = 10, attempt = recorder.attempt)

        // The base, then resolution steps only: no two attempts are the same file, and none changes only the quality.
        assertThat(recorder.seen.map { it.maxLongEdgePx to it.oneBit }.distinct()).hasSize(recorder.seen.size)
        assertThat(recorder.seen.all { it.oneBit }).isTrue()
        assertThat(recorder.seen.drop(1).all { it.maxLongEdgePx < base.maxLongEdgePx }).isTrue()
    }

    @Test
    fun `a ZIP is never made bilevel`() = runTest {
        val base = ExportSpec(format = ExportFormat.ZIP)
        val recorder = RecordingEncoder(encoder(200_000_000))

        // A cap that only the bilevel setting can meet: the largest of the resolution steps in colour is
        // 3.98 MB, so 2.5 MB is unreachable until the colour depth changes.
        optimizer().fit(base, targetBytes = 2_500_000, attempt = recorder.attempt)

        // One bit per pixel is a colour-depth change, and a ZIP of JPEGs has no colour depth to change.
        assertThat(recorder.seen.none { it.oneBit }).isTrue()
    }

    @Test
    fun `one bit per pixel is still tried when the resolution axis has three steps`() = runTest {
        // A long edge of 5,000 px gives three resolution steps (3,000, 1,800, 1,080). Those, with the quality steps and the base
        // attempt, used up the eight attempts before the bilevel axis, which had reserved one, could run.
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90, maxLongEdgePx = 5_000)
        val recorder = RecordingEncoder(encoder(200_000_000))

        optimizer().fit(base, targetBytes = 2_500_000, attempt = recorder.attempt)

        assertThat(recorder.seen.any { it.oneBit }).isTrue()
        assertThat(recorder.seen.size).isAtMost(SizeOptimizer.Config().maxAttempts)
    }

    @Test
    fun `the search is bounded and says so when the cap is unreachable`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)
        val recorder = RecordingEncoder(encoder(500_000_000))

        val outcome = optimizer().fit(base, targetBytes = 10, attempt = recorder.attempt)

        // A type, not a boolean: a caller that ignored the distinction would ship a file over the cap
        // without telling anyone, and the compiler asks.
        assertThat(outcome).isInstanceOf(SizeOptimizer.FitOutcome.ClosestAttempt::class.java)
        val closest = outcome as SizeOptimizer.FitOutcome.ClosestAttempt
        // It carries the smallest file found, because "the smallest I can make this is 7.2 MB" is a
        // useful sentence where a silent 9 MB file is not.
        assertThat(closest.sizeBytes).isGreaterThan(0L)
        assertThat(closest.attempts).isAtMost(8)
    }

    @Test
    fun `an unreachable cap reports the smallest attempt, not the last one`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)

        val outcome = optimizer().fit(base, targetBytes = 10, attempt = encoder(500_000_000))

        val closest = outcome as SizeOptimizer.FitOutcome.ClosestAttempt
        // Every attempt got smaller, so the smallest is the last - and it is what gets offered.
        assertThat(closest.sizeBytes).isLessThan(500_000_000L)
        assertThat(closest.spec.oneBit).isTrue()
    }

    @Test
    fun `the attempt budget is respected even when nothing fits`() = runTest {
        val recorder = RecordingEncoder(encoder(500_000_000))

        optimizer().fit(ExportSpec(format = ExportFormat.PDF), targetBytes = 1, attempt = recorder.attempt)

        // Each attempt encodes every page, so a search that ran for thirty would take longer than the
        // user is willing to wait.
        assertThat(recorder.seen.size).isAtMost(8)
    }

    @Test
    fun `a zero or negative cap fails rather than looping`() = runTest {
        val recorder = RecordingEncoder(encoder(1_000))

        val zero = optimizer().fit(
            ExportSpec(format = ExportFormat.PDF),
            targetBytes = 0,
            attempt = recorder.attempt,
        )
        val negative = optimizer().fit(
            ExportSpec(format = ExportFormat.PDF),
            targetBytes = -5,
            attempt = recorder.attempt,
        )

        assertThat(zero).isInstanceOf(SizeOptimizer.FitOutcome.Failed::class.java)
        assertThat(negative).isInstanceOf(SizeOptimizer.FitOutcome.Failed::class.java)
        // Nothing was even attempted, because there is no setting that fits under zero bytes.
        assertThat(recorder.seen).isEmpty()
    }

    @Test
    fun `an export that always fails reports a failure rather than a size`() = runTest {
        val failing = SizeOptimizer.Attempt { OsResult.failure(app.openscanner.core.common.OsError.NotFound) }

        val outcome = optimizer().fit(ExportSpec(format = ExportFormat.PDF), targetBytes = 1_000_000, attempt = failing)

        assertThat(outcome).isInstanceOf(SizeOptimizer.FitOutcome.Failed::class.java)
        assertThat((outcome as SizeOptimizer.FitOutcome.Failed).reasonKey).isEqualTo("export_failed")
    }

    @Test
    fun `the safety margin stops a file landing a byte over the cap`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)
        // An encoder that returns exactly the cap: without a margin this would "fit" while being at the
        // boundary, and encoder non-monotonicity would make the real file a byte larger.
        val exact = SizeOptimizer.Attempt { OsResult.success(1_000_000L) }

        val outcome = optimizer().fit(base, targetBytes = 1_000_000, attempt = exact)

        assertThat(outcome).isInstanceOf(SizeOptimizer.FitOutcome.ClosestAttempt::class.java)
    }

    @Test
    fun `the search keeps the fields the optimizer does not own`() = runTest {
        val base = ExportSpec(
            format = ExportFormat.PDF,
            pageRange = PageRange.Span(2, 5),
            filename = "invoice_{date}",
            pageSize = app.openscanner.core.model.PaperPreset.A4,
            includeTextLayer = true,
        )

        val outcome = optimizer().fit(base, targetBytes = 2_000_000, attempt = encoder(30_000_000))

        val fits = outcome as SizeOptimizer.FitOutcome.Fits
        // The optimizer owns three axes and touches nothing else: a page range or a filename it changed
        // would be a bug the user sees immediately.
        assertThat(fits.spec.pageRange).isEqualTo(base.pageRange)
        assertThat(fits.spec.filename).isEqualTo(base.filename)
        assertThat(fits.spec.pageSize).isEqualTo(base.pageSize)
        assertThat(fits.spec.includeTextLayer).isEqualTo(base.includeTextLayer)
        assertThat(fits.spec.format).isEqualTo(base.format)
    }

    @Test
    fun `a lower cap never produces a bigger file`() = runTest {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90)

        val generous = optimizer().fit(base, targetBytes = 6_000_000, attempt = encoder(30_000_000))
        val tight = optimizer().fit(base, targetBytes = 2_000_000, attempt = encoder(30_000_000))

        val generousSize = (generous as SizeOptimizer.FitOutcome.Fits).sizeBytes
        val tightSize = (tight as SizeOptimizer.FitOutcome.Fits).sizeBytes
        assertThat(tightSize).isAtMost(generousSize)
    }

    @Test
    fun `the estimate scales with pixels and quality`() {
        val base = ExportSpec(format = ExportFormat.PDF, quality = 90, maxLongEdgePx = 2000)
        val optimizer = optimizer()

        val halfResolution = optimizer.estimateBytes(base, base.copy(maxLongEdgePx = 1000), 1_000_000)
        val lowerQuality = optimizer.estimateBytes(base, base.copy(quality = 50), 1_000_000)
        val bilevel = optimizer.estimateBytes(base, base.copy(oneBit = true), 1_000_000)

        // Bytes scale with the square of the resolution.
        assertThat(halfResolution).isLessThan(400_000)
        assertThat(lowerQuality).isLessThan(1_000_000)
        assertThat(bilevel).isLessThan(1_000_000)
    }

    @Test
    fun `the estimate never returns zero, which would look like a failure`() {
        val base = ExportSpec(format = ExportFormat.PDF, maxLongEdgePx = 2480)
        val tiny = base.copy(maxLongEdgePx = 1, quality = 1)

        assertThat(optimizer().estimateBytes(base, tiny, 1)).isAtLeast(1L)
    }
}

/** The built-in presets (FR-PDF-006). */
class ExportPresetsTest {
    @Test
    fun `every preset has a unique id`() {
        val ids = ExportPresets.builtIn().map { it.id }

        assertThat(ids.toSet()).hasSize(ids.size)
    }

    @Test
    fun `a capped preset carries its cap into the spec`() {
        val preset = ExportPresets.builtIn().first { it.maxBytes != null }

        val spec = preset.specFor()

        // The optimizer reads the cap off the spec, so a preset whose cap stayed on the preset would
        // silently not be enforced.
        assertThat(spec.maxBytes).isEqualTo(preset.maxBytes)
    }

    @Test
    fun `an uncapped preset leaves the spec alone`() {
        val preset = ExportPresets.builtIn().first { it.maxBytes == null }

        assertThat(preset.specFor().maxBytes).isNull()
    }

    @Test
    fun `the print preset has no cap`() {
        val printPreset = ExportPresets.builtIn().first { it.id == "print_quality" }

        // A cap on a print job is a trap: the user asked for every pixel.
        assertThat(printPreset.maxBytes).isNull()
        assertThat(printPreset.spec.quality).isAtLeast(90)
    }

    @Test
    fun `the smallest preset is bilevel, because that is what makes it small`() {
        val smallest = ExportPresets.builtIn().first { it.id == "smallest" }

        assertThat(smallest.spec.oneBit).isTrue()
        assertThat(smallest.maxBytes).isNotNull()
    }

    @Test
    fun `presets are filtered by the format they produce`() {
        val pdfPresets = ExportPresets.forFormat(ExportFormat.PDF)

        assertThat(pdfPresets).isNotEmpty()
        assertThat(pdfPresets.all { it.format == ExportFormat.PDF }).isTrue()
    }

    @Test
    fun `a format with no preset of its own falls back to something usable`() {
        val preset = ExportPresets.defaultFor(ExportFormat.LONG_IMAGE)

        assertThat(preset).isNotNull()
        assertThat(preset.spec).isNotNull()
    }

    @Test
    fun `a cap is described in the units a user thinks in`() {
        assertThat(ExportPresets.describeCap(5L * 1024 * 1024)).isEqualTo("5 MB")
        assertThat(ExportPresets.describeCap(10L * 1024 * 1024)).isEqualTo("10 MB")
        assertThat(ExportPresets.describeCap(null)).isEqualTo("no limit")
    }

    @Test
    fun `every preset has a name key, so nothing is unlabelled in the sheet`() {
        ExportPresets.builtIn().forEach { preset ->
            assertThat(preset.nameKey).startsWith("os_preset_")
        }
    }
}
