// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class CompressPlannerTest {
    /**
     * A size that falls as the setting gets smaller: the shape a real encoder has, and the one the search relies on. Black and white
     * is one bit a pixel, so it is far below any tonal setting.
     */
    private fun sizeOf(setting: PdfCompression): Long =
        if (setting.colorMode == PdfColorMode.BLACK_AND_WHITE) 1_000L else setting.maxDpi.toLong() * setting.jpegQuality * 1_000L

    @Test
    fun `the four tonal presets are ordered from the highest quality to the smallest`() {
        val sizes = CompressPreset.entries.take(4).map { sizeOf(it.setting) }

        assertThat(sizes).isInOrder(compareBy<Long> { -it })
    }

    @Test
    fun `grayscale and black and white are presets that change the tone, not the resolution alone`() {
        assertThat(CompressPreset.GRAYSCALE.setting.colorMode).isEqualTo(PdfColorMode.GRAYSCALE)
        assertThat(CompressPreset.BLACK_AND_WHITE.setting.colorMode).isEqualTo(PdfColorMode.BLACK_AND_WHITE)
        assertThat(CompressPreset.BALANCED.setting.colorMode).isEqualTo(PdfColorMode.KEEP)
    }

    @Test
    fun `black and white is reachable by the size search, as the smallest rung`() = runTest {
        val fit = CompressPlanner.fit(targetBytes = 2_000L) { sizeOf(it) }

        assertThat(fit.setting.colorMode).isEqualTo(PdfColorMode.BLACK_AND_WHITE)
    }

    @Test
    fun `the ladder falls from the best setting to the smallest, so a bisection can rely on it`() {
        val sizes = CompressPlanner.LADDER.map { sizeOf(it) }

        assertThat(sizes).isInOrder(compareBy<Long> { -it })
    }

    @Test
    fun `when every setting fits, the best one is chosen`() = runTest {
        val fit = CompressPlanner.fit(targetBytes = Long.MAX_VALUE / 2) { sizeOf(it) }

        assertThat(fit).isEqualTo(CompressFit.Fits(CompressPlanner.LADDER.first(), sizeOf(CompressPlanner.LADDER.first())))
    }

    @Test
    fun `the best setting under the target is chosen, not the smallest`() = runTest {
        // The budget is the target less the safety margin, so the target is raised by it: rung 4 fits and rung 3 does not.
        val target = (sizeOf(CompressPlanner.LADDER[4]) / CompressPlanner.SAFETY_MARGIN).toLong() + 1_000L

        val fit = CompressPlanner.fit(target) { sizeOf(it) } as CompressFit.Fits

        assertThat(fit.setting).isEqualTo(CompressPlanner.LADDER[4])
        assertThat(fit.predictedBytes).isAtMost((target * CompressPlanner.SAFETY_MARGIN).toLong())
    }

    @Test
    fun `the search keeps the margin the scan optimizer keeps, so a setting just under the target is not chosen`() = runTest {
        val rung = CompressPlanner.LADDER[4]
        val target = (sizeOf(rung) / CompressPlanner.SAFETY_MARGIN).toLong() - 1L

        val fit = CompressPlanner.fit(target) { sizeOf(it) }

        assertThat(fit.setting).isNotEqualTo(rung)
    }

    @Test
    fun `when even the smallest setting is too big, the closest attempt is reported as not reached`() = runTest {
        val fit = CompressPlanner.fit(targetBytes = 1L) { sizeOf(it) }

        assertThat(fit).isInstanceOf(CompressFit.Closest::class.java)
        assertThat(fit.setting).isEqualTo(CompressPlanner.LADDER.last())
    }

    @Test
    fun `when the smallest rung misses but a lower one fits, that rung is chosen rather than the target called unreachable`() = runTest {
        // A scan that is black and white at 300 dpi can come out larger than a grey one at 50 dpi, so the last rung is not the smallest.
        val rung = CompressPlanner.LADDER[9]
        val target = (sizeOf(rung) / CompressPlanner.SAFETY_MARGIN).toLong() + 1_000L

        val fit = CompressPlanner.fit(target) { if (it.colorMode == PdfColorMode.BLACK_AND_WHITE) 9_000_000L else sizeOf(it) }

        assertThat(fit).isInstanceOf(CompressFit.Fits::class.java)
        assertThat(fit.setting).isEqualTo(rung)
    }

    @Test
    fun `the search asks the predictor about few settings, not the whole ladder`() = runTest {
        var asked = 0
        CompressPlanner.fit(targetBytes = sizeOf(CompressPlanner.LADDER[6])) {
            asked++
            sizeOf(it)
        }

        assertThat(asked).isLessThan(CompressPlanner.LADDER.size)
        assertThat(asked).isAtMost(5)
    }

    @Test
    fun `a custom ladder is searched the same way`() = runTest {
        val ladder = listOf(PdfCompression(300, 90), PdfCompression(150, 60), PdfCompression(72, 30))

        val fit = CompressPlanner.fit(
            targetBytes = (sizeOf(ladder[1]) / CompressPlanner.SAFETY_MARGIN).toLong() + 1_000L,
            ladder = ladder,
        ) { sizeOf(it) }

        assertThat(fit.setting).isEqualTo(ladder[1])
    }

    @Test
    fun `a settings ladder must not be empty`() = runTest {
        var failed = false
        try {
            CompressPlanner.fit(targetBytes = 1L, ladder = emptyList()) { 0L }
        } catch (expected: IllegalArgumentException) {
            failed = true
        }

        assertThat(failed).isTrue()
    }

    @Test
    fun `compression settings outside the writer's range are refused`() {
        var failed = false
        try {
            PdfCompression(maxDpi = 10, jpegQuality = 50)
        } catch (expected: IllegalArgumentException) {
            failed = true
        }
        assertThat(failed).isTrue()
    }
}
