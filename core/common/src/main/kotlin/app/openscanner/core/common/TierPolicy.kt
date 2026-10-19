// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

/**
 * What each [DeviceTier] changes (M1 1.24-01, FR-UX-016): every value that depends on how much memory and how many cores a
 * phone has is read from here, so "the Lite tier" is one table and not a scatter of `if (lowRam)`.
 *
 * The Lite tier is the same app with less running at once, not a smaller one: no feature is taken away, and what a Lite phone
 * does differently is how fast it looks at the viewfinder, how many jobs it runs side by side, how big a picture it asks the
 * text detector to read, and how much memory the model runtime is allowed to keep.
 */
data class TierPolicy(
    val tier: DeviceTier,
    /** The shortest gap between two viewfinder frames the detector looks at, in milliseconds; 0 looks at every frame offered. */
    val analysisIntervalMillis: Long,
    /** How many CPU-bound jobs (imaging, OCR, export) run at the same time. */
    val workerParallelism: Int,
    /**
     * The longest side, in pixels, the text detector is shown; a page is shrunk to it, and the recogniser still reads the full-size
     * page. The same on every tier: 960 on the Lite tier was measured and lost the trailing `<` of a passport's machine-readable
     * line and every word of a small test page, so the saving is not worth the reading.
     */
    val textDetectionLongSide: Int,
    /** The longest side, in pixels, a page is decoded to for text; the recogniser's strips are cut from this picture. */
    val recognitionMaxEdgePx: Int,
    /** The most pixels a straightened page may have; a larger outline is drawn smaller, in the same shape. */
    val maxRenderPixels: Long,
    /** How many lines of text the recogniser reads in one run; a wide line costs hundreds of MB of working memory per run (M1 1.24). */
    val recognitionBatchSize: Int,
    /**
     * Whether the model runtime keeps the memory it allocated for a model that is shown a different shape every time. The
     * arena makes the next page faster and, measured, holds on to several hundred MB between pages on a phone that has few.
     */
    val modelArena: Boolean,
    /** Whether the glass is held at its cheapest tier whatever the phone's Android version could draw. */
    val frostedGlassOnly: Boolean,
    /**
     * How many pages of one document are rendered and read at the same time (M1 1.8-14). Each page in flight holds its decoded
     * picture and the recogniser's working memory, so only a phone with room for two does two.
     */
    val pagesAtOnce: Int = 1,
) {
    companion object {
        fun of(tier: DeviceTier): TierPolicy = when (tier) {
            DeviceTier.T0_LITE -> TierPolicy(
                tier = tier,
                analysisIntervalMillis = 150,
                workerParallelism = 1,
                textDetectionLongSide = 1280,
                recognitionMaxEdgePx = 2000,
                recognitionBatchSize = 2,
                maxRenderPixels = 9_000_000L,
                modelArena = false,
                frostedGlassOnly = true,
            )

            DeviceTier.T1_STANDARD -> TierPolicy(
                tier = tier,
                analysisIntervalMillis = 0,
                workerParallelism = 2,
                textDetectionLongSide = 1280,
                recognitionMaxEdgePx = 2600,
                recognitionBatchSize = 8,
                maxRenderPixels = 24_000_000L,
                modelArena = true,
                frostedGlassOnly = false,
            )

            DeviceTier.T2_FLAGSHIP -> TierPolicy(
                tier = tier,
                analysisIntervalMillis = 0,
                workerParallelism = 4,
                textDetectionLongSide = 1280,
                recognitionMaxEdgePx = 2600,
                recognitionBatchSize = 8,
                maxRenderPixels = 36_000_000L,
                modelArena = true,
                frostedGlassOnly = false,
                pagesAtOnce = 2,
            )
        }
    }
}
