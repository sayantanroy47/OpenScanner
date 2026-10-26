// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression

/** The named compression presets (FR-PDF-004): how far images are downsampled and how hard they are compressed. */
enum class CompressPreset(val setting: PdfCompression) {
    /** Images kept sharp for print; a modest saving. */
    HIGH_QUALITY(PdfCompression(maxDpi = 300, jpegQuality = 90)),

    /** The default: a readable scan at a much smaller size. */
    BALANCED(PdfCompression(maxDpi = 150, jpegQuality = 75)),

    /** For email and forms: text stays legible, photographs soften. */
    SMALL(PdfCompression(maxDpi = 110, jpegQuality = 60)),

    /** The smallest the presets go: for a quick look, not for print. */
    SMALLEST(PdfCompression(maxDpi = 72, jpegQuality = 40)),

    /** Colour turned to grey, for a scan that is only read: smaller than the colour presets, with its detail kept. */
    GRAYSCALE(PdfCompression(maxDpi = 150, jpegQuality = 70, colorMode = PdfColorMode.GRAYSCALE)),

    /** Black and white, one bit per pixel: for text documents, the smallest a scan can be. */
    BLACK_AND_WHITE(PdfCompression(maxDpi = 300, jpegQuality = 75, colorMode = PdfColorMode.BLACK_AND_WHITE)),
}

/** The outcome of a target-size search: a setting that fits, or the smallest one tried when none does. */
sealed interface CompressFit {
    val setting: PdfCompression
    val predictedBytes: Long

    /** [setting] comes in under the target, with its predicted size. */
    data class Fits(override val setting: PdfCompression, override val predictedBytes: Long) : CompressFit

    /** Nothing in the ladder comes in under the target; [setting] is the smallest the ladder reaches. */
    data class Closest(override val setting: PdfCompression, override val predictedBytes: Long) : CompressFit
}

/**
 * The target-size mode of compression (FR-PDF-004, the "Fit under X" logic of FR-PDF-005 extended to any PDF).
 *
 * The search walks a ladder of settings from the best quality to the smallest. Sizes fall as the ladder goes down, so the
 * search bisects it: it asks the predictor about the settings it needs, not about all of them, and it settles on the best
 * setting whose predicted size is under the target with the same margin the scan optimizer keeps (SizeOptimizer).
 */
object CompressPlanner {
    /** Best quality first, smallest last. Each rung lowers the downsampling or the JPEG quality. */
    val LADDER: List<PdfCompression> = listOf(
        PdfCompression(maxDpi = 300, jpegQuality = 90),
        PdfCompression(maxDpi = 300, jpegQuality = 75),
        PdfCompression(maxDpi = 200, jpegQuality = 75),
        PdfCompression(maxDpi = 150, jpegQuality = 75),
        PdfCompression(maxDpi = 150, jpegQuality = 60),
        PdfCompression(maxDpi = 110, jpegQuality = 60),
        PdfCompression(maxDpi = 110, jpegQuality = 45),
        PdfCompression(maxDpi = 72, jpegQuality = 45),
        PdfCompression(maxDpi = 72, jpegQuality = 30),
        PdfCompression(maxDpi = 50, jpegQuality = 30),
        // Black and white is the smallest rung: a text page is a fraction of a colour one at any resolution.
        PdfCompression(maxDpi = 300, jpegQuality = 75, colorMode = PdfColorMode.BLACK_AND_WHITE),
    )

    /**
     * Finds the best rung of [ladder] whose predicted size is under [targetBytes]. [predict] gives the predicted size of the
     * whole file at a setting; it is called only for the rungs the bisection needs.
     */
    suspend fun fit(
        targetBytes: Long,
        ladder: List<PdfCompression> = LADDER,
        predict: suspend (PdfCompression) -> Long,
    ): CompressFit {
        require(ladder.isNotEmpty()) { "the ladder has no settings" }
        val budget = (targetBytes * SAFETY_MARGIN).toLong()
        val smallestBytes = predict(ladder.last())
        if (smallestBytes > budget) return fallBack(ladder, budget, smallestBytes, predict)

        var low = 0
        var high = ladder.lastIndex
        var best = ladder.lastIndex
        var bestBytes = smallestBytes
        while (low <= high) {
            val middle = (low + high) ushr 1
            val bytes = predict(ladder[middle])
            if (bytes <= budget) {
                best = middle
                bestBytes = bytes
                high = middle - 1
            } else {
                low = middle + 1
            }
        }
        return CompressFit.Fits(ladder[best], bestBytes)
    }

    /**
     * The ladder is not strictly monotonic: the black-and-white rung at its end is not always the smallest, so when the smallest
     * rung misses the budget the others are tried from the best quality down. The target counts as unreachable only when none fits,
     * and then the smallest rung measured is the one reported.
     */
    private suspend fun fallBack(
        ladder: List<PdfCompression>,
        budget: Long,
        smallestBytes: Long,
        predict: suspend (PdfCompression) -> Long,
    ): CompressFit {
        var closest = ladder.last() to smallestBytes
        for (rung in ladder.dropLast(1)) {
            val bytes = predict(rung)
            if (bytes <= budget) return CompressFit.Fits(rung, bytes)
            if (bytes < closest.second) closest = rung to bytes
        }
        return CompressFit.Closest(closest.first, closest.second)
    }

    /** The same margin as [SplitPlanner.SAFETY_MARGIN] and SizeOptimizer: encoders are not perfectly monotonic. */
    const val SAFETY_MARGIN = SplitPlanner.SAFETY_MARGIN
}
