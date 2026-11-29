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
     * page. 1600 on every tier (A3-014, measured on the stress set: 1600 read 0.06 CER against 0.21 at 1280, for about 11 per cent
     * more detection time). The Lite tier was 1280 until A3-009 (round 3) measured it dropping a whole line of 8 pt Georgia (CER
     * 0.126 at 1280 against 0.003 at 1600); a slower page is better than a silently missing line, and Lite still decodes photographs
     * smaller ([decodeLongEdgePx]), which keeps its memory below the standard tier's. 960 on any tier was measured and lost the
     * trailing `<` of a passport's machine-readable line and every word of a small test page, so it is not used.
     */
    val textDetectionLongSide: Int,
    /**
     * The most pixels the text detector runs through its network at once; a larger picture is run in overlapping bands. The
     * network's working memory grows with the area it is shown, and at 1600 one run held about 170 MB more than a Lite phone
     * has room for (DEFERRALS 1.24-02), so the Lite tier runs a page in three bands of under half its area each (a letter page at
     * 1600 is 1248 x 1600; two bands left the 100-page lane's peak at the ceiling) and keeps the 1600 reading. On the rendered
     * fixtures the bands read every page as the whole does. The other tiers run a page whole.
     */
    val textDetectionRunPixels: Long = Long.MAX_VALUE,
    /** The longest side, in pixels, a page is decoded to for text; the recogniser's strips are cut from this picture. */
    val recognitionMaxEdgePx: Int,
    /** The most pixels a straightened page may have; a larger outline is drawn smaller, in the same shape. */
    val maxRenderPixels: Long,
    /**
     * The longest side, in pixels, a photograph is decoded to before its page is straightened (S5-009). A 48-50 MP photo decoded to
     * 3,508 px gives a page about 210 dpi on A4; the larger values cost memory per warp (about 100 MB at 6,000 px), so each tier
     * sets its own. The Lite tier is lower to keep its memory; the flagship value is held at the standard one until a peak-heap
     * measurement on a flagship phone has been made.
     */
    val decodeLongEdgePx: Int,
    /** How many lines of text the recogniser reads in one run; a wide line costs hundreds of MB of working memory per run (M1 1.24). */
    val recognitionBatchSize: Int,
    /**
     * Whether the model runtime keeps the memory a model's runs allocated (its arena) while the model is open. The arena makes the
     * next run faster and, measured, holds on to several hundred MB between pages on a phone that has few: a model fed a new shape
     * for every page grows it with the pages, and a fixed-shape page model keeps its largest run (137 MB for the shadow model,
     * DEFERRALS 1.24-02). On the Lite tier no model keeps one.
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
                decodeLongEdgePx = 3000,
                analysisIntervalMillis = 150,
                workerParallelism = 1,
                textDetectionLongSide = 1600,
                textDetectionRunPixels = 950_000L,
                recognitionMaxEdgePx = 2000,
                recognitionBatchSize = 2,
                maxRenderPixels = 9_000_000L,
                modelArena = false,
                frostedGlassOnly = true,
            )

            DeviceTier.T1_STANDARD -> TierPolicy(
                tier = tier,
                decodeLongEdgePx = 3508,
                analysisIntervalMillis = 0,
                workerParallelism = 2,
                textDetectionLongSide = 1600,
                recognitionMaxEdgePx = 2600,
                recognitionBatchSize = 8,
                maxRenderPixels = 24_000_000L,
                modelArena = true,
                frostedGlassOnly = false,
            )

            DeviceTier.T2_FLAGSHIP -> TierPolicy(
                tier = tier,
                decodeLongEdgePx = 3508,
                analysisIntervalMillis = 0,
                workerParallelism = 4,
                textDetectionLongSide = 1600,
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
