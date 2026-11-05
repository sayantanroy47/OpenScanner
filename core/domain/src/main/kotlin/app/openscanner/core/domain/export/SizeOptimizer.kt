// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsResult
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fitting an export under a byte cap (FR-PDF-005, ARD 13.2).
 *
 * The feature is "Fit under 5 MB", and the hard part is not shrinking a file - JPEG quality does that -
 * it is shrinking it *as little as possible* and knowing when to stop. A naive loop that halves the
 * quality until the file fits produces a 5 MB cap met by a 900 KB file, which is a worse scan than the
 * user asked for.
 *
 * So the search is a **bracketing search over the one ordered axis that matters**, with the other axes
 * stepped only when quality alone cannot get there:
 *
 * ```
 * 1. quality, from the user's own setting down to the floor
 * 2. resolution, halved, with quality reset to the top of its range
 * 3. colour depth, to one bit per pixel, which is the last resort
 * ```
 *
 * Each axis is ordered by how much it costs the user: quality loss is gradual and expected, resolution
 * loss is visible as softness, and going bilevel turns a photograph into a silhouette. The search stops
 * at the first setting that fits, so the cheapest axis is spent first and the expensive one only when
 * it has to be.
 *
 * **The search is bounded and the bound is stated.** At most [MAX_ATTEMPTS] exports are built, because
 * each one encodes every page and a search that ran for thirty attempts would take longer than the user
 * is willing to wait. When the cap cannot be met within the bound, the result says so rather than
 * pretending: [FitOutcome.ClosestAttempt] carries the smallest file found and the spec that produced
 * it, and the caller tells the user the cap was not reachable instead of silently shipping a bigger
 * file.
 */
class SizeOptimizer(
    private val dispatchers: AppDispatchers,
    private val config: Config = Config(),
) {
    /** The search's parameters, exposed so a test can pin the behaviour without pinning the numbers. */
    data class Config(
        /** The lowest quality the search will try before moving to resolution. */
        val minimumQuality: Int = 40,
        /** How much quality drops per attempt while bracketing. */
        val qualityStep: Int = 10,
        /** The smallest long edge, in pixels, the search will go to. */
        val minimumLongEdge: Int = 1000,
        /**
         * How much the long edge drops per resolution attempt.
         *
         * 0.6 rather than 0.75 because pixels scale with the square: 0.75 needs five steps to halve
         * them and five steps is most of the attempt budget, so the axis could not reach far enough to
         * matter. 0.6 halves the pixels in about two.
         */
        val resolutionStep: Float = 0.6f,
        /** How many exports the search may build. */
        val maxAttempts: Int = 8,
        /**
         * How close to the cap counts as fitting.
         *
         * 4% under rather than exactly at it: encoders are not perfectly monotonic in quality, and a
         * result landing one byte over the cap because of that would be a bug the user sees.
         */
        val safetyMargin: Float = 0.96f,
    )

    /**
     * What the search found.
     *
     * [Fits] and [ClosestAttempt] are deliberately different types rather than one with a boolean: a
     * caller that ignores the distinction would ship a file over the cap without telling anyone, and
     * making it a type means the compiler asks.
     */
    sealed interface FitOutcome {
        /** The cap was met. [spec] is the setting to export with, and [sizeBytes] is what it produced. */
        data class Fits(val spec: ExportSpec, val sizeBytes: Long, val attempts: Int) : FitOutcome

        /**
         * The cap could not be met within [Config.maxAttempts].
         *
         * Carries the smallest file the search found, so the caller can offer it - "the smallest I can
         * make this is 7.2 MB" is a useful sentence, where a silent 9 MB file is not.
         */
        data class ClosestAttempt(
            val spec: ExportSpec,
            val sizeBytes: Long,
            val attempts: Int,
        ) : FitOutcome

        /** The export failed at every setting, which is a storage or encoder problem rather than a size one. */
        data class Failed(val reasonKey: String) : FitOutcome
    }

    /** One export attempt's result: what it made, and how big it was. */
    fun interface Attempt {
        suspend fun export(spec: ExportSpec): OsResult<Long>
    }

    /**
     * Searches for a setting whose export fits under [targetBytes].
     *
     * @param base the spec the user chose. The search keeps its format, page range, paper size and
     *   filename and changes only the three axes it owns: quality, resolution and colour depth.
     * @param targetBytes the cap.
     * @param attempt builds the export for a spec and returns its size in bytes. It is a function rather
     *   than an exporter so the search can be tested without encoding a single image - which is the
     *   whole reason this class has tests that run in milliseconds instead of minutes.
     */
    suspend fun fit(
        base: ExportSpec,
        targetBytes: Long,
        attempt: Attempt,
    ): FitOutcome = withContext(dispatchers.io) {
        if (targetBytes <= 0L) return@withContext FitOutcome.Failed("export_invalid_target")

        var attempts = 0
        var bestSpec: ExportSpec? = null
        var bestSize = Long.MAX_VALUE
        val effectiveTarget = (targetBytes * config.safetyMargin).toLong()

        /**
         * Tries one setting. Returns true when it fits, and records the best-so-far either way so a
         * failed search still has something to offer.
         */
        suspend fun trySpec(spec: ExportSpec): Boolean {
            if (attempts >= config.maxAttempts) return false
            attempts++
            val size = attempt.export(spec).getOrNull() ?: return false
            if (size in 1 until bestSize) {
                bestSize = size
                bestSpec = spec
            }
            return size in 1..effectiveTarget
        }

        // The user's own setting first: if it already fits, nothing about their export changes, which is
        // the outcome they are hoping for.
        if (trySpec(base)) {
            return@withContext FitOutcome.Fits(base, bestSize, attempts)
        }

        // The attempt budget is split between the axes rather than shared first-come-first-served.
        //
        // This is the bug the tests found: with one shared budget, a base quality of 95 let the quality
        // loop take all eight attempts, and the resolution and bilevel axes were never reached at all -
        // so a cap that quality alone could not meet reported "unreachable" while a setting that *would*
        // have met it existed. Reserving attempts per axis is what makes the ordered search actually
        // ordered.
        val qualityBudget = (config.maxAttempts - RESOLUTION_RESERVE - BILEVEL_RESERVE)
            .coerceAtLeast(1)

        // Axis one: quality. The cheapest thing to give up and the least visible.
        var quality = base.quality
        var qualityAttempts = 0
        // A one-bit PDF page is a G4 bitmap, which has no quality: every quality step would build the same file again (A4a-003), so
        // a one-bit search goes straight to resolution.
        val qualityMatters = !(base.oneBit && base.format == ExportFormat.PDF)
        while (qualityMatters && quality - config.qualityStep >= config.minimumQuality && qualityAttempts < qualityBudget) {
            quality -= config.qualityStep
            qualityAttempts++
            val candidate = base.copy(quality = quality)
            if (trySpec(candidate)) {
                return@withContext FitOutcome.Fits(candidate, bestSize, attempts)
            }
        }

        // Axis two: resolution, with quality at the floor of what quality alone reached. Resolution is
        // spent only after quality, because softness is more visible than a lower quality setting.
        var longEdge = base.maxLongEdgePx
        var resolutionAttempts = 0
        // The last attempt is left for the bilevel axis: a base with three resolution steps (a long edge of about 4,600 px or more)
        // would otherwise spend the whole budget here, and the one-bit setting, the last resort, would never be tried.
        while (longEdge * config.resolutionStep >= config.minimumLongEdge &&
            resolutionAttempts < RESOLUTION_RESERVE &&
            attempts < config.maxAttempts - BILEVEL_RESERVE
        ) {
            longEdge = (longEdge * config.resolutionStep).roundToInt()
            resolutionAttempts++
            val candidate = base.copy(
                quality = quality.coerceAtLeast(config.minimumQuality),
                maxLongEdgePx = longEdge,
            )
            if (trySpec(candidate)) {
                return@withContext FitOutcome.Fits(candidate, bestSize, attempts)
            }
        }

        // Axis three: one bit per pixel. The last resort, and only for a format that can carry it.
        // A search that started one-bit has tried it at every resolution already; the same setting again would be a wasted build.
        if (base.format == ExportFormat.PDF && !base.oneBit && attempts < config.maxAttempts) {
            val bilevel = base.copy(
                quality = quality.coerceAtLeast(config.minimumQuality),
                maxLongEdgePx = longEdge,
                oneBit = true,
            )
            if (trySpec(bilevel)) {
                return@withContext FitOutcome.Fits(bilevel, bestSize, attempts)
            }
        }

        val closest = bestSpec
        if (closest == null) {
            return@withContext FitOutcome.Failed("export_failed")
        }
        FitOutcome.ClosestAttempt(closest, bestSize, attempts)
    }

    /**
     * The size a setting is expected to produce, without building it.
     *
     * Used to *start* the search near the answer rather than at the top of the range, which is what
     * keeps a large document inside the attempt budget. It is a model, not a measurement: the search
     * verifies whatever it suggests, so a bad estimate costs an attempt rather than a wrong result.
     *
     * The model is that bytes scale with pixels and roughly exponentially with quality, which is the
     * shape every JPEG encoder has.
     */
    fun estimateBytes(base: ExportSpec, spec: ExportSpec, knownBytes: Long): Long =
        SizeModel.estimate(base, spec, knownBytes)

    private companion object {
        /**
         * The attempts the resolution axis is guaranteed, and the bilevel axis.
         *
         * Reserved rather than competed for, because an axis that can be starved by the one before it is
         * an axis that does not exist.
         */
        const val RESOLUTION_RESERVE = 3
        const val BILEVEL_RESERVE = 1
    }
}

/**
 * The built-in export presets (FR-PDF-006).
 *
 * Presets exist because a user who exports to the same portal every week should not re-answer the same
 * four questions. They are data, not code: a preset is a name, a cap and a spec, so a user's own preset
 * and a built-in one are the same kind of thing - which is what makes "duplicate and edit" possible.
 */
object ExportPresets {
    /** A named export configuration. */
    data class Preset(
        val id: String,
        val nameKey: String,
        val format: ExportFormat,
        /** The cap the optimizer aims for, or null when the preset does not cap. */
        val maxBytes: Long?,
        val spec: ExportSpec,
        val isBuiltIn: Boolean = true,
        /** The name a person gave their own preset; null for a built-in one, whose name is [nameKey]'s string. */
        val displayName: String? = null,
    ) {
        /** The spec this preset should actually export with, taking the cap into account. */
        fun specFor(): ExportSpec = if (maxBytes == null) spec else spec.copy(maxBytes = maxBytes)
    }

    /**
     * The presets every install ships with.
     *
     * Each one exists because a real document portal asks for exactly it, which is why the caps are the
     * round numbers those portals use rather than numbers chosen for the algorithm's convenience.
     */
    fun builtIn(): List<Preset> = listOf(
        Preset(
            id = "smallest",
            nameKey = "os_preset_smallest",
            format = ExportFormat.PDF,
            // "As small as it goes" is still a cap, just a very low one: the optimizer needs a target.
            maxBytes = 1_000_000L,
            spec = ExportSpec(format = ExportFormat.PDF, quality = 60, oneBit = true),
        ),
        Preset(
            id = "email_5mb",
            nameKey = "os_preset_email_5mb",
            format = ExportFormat.PDF,
            maxBytes = 5L * 1024 * 1024,
            spec = ExportSpec(format = ExportFormat.PDF, quality = 88),
        ),
        Preset(
            id = "email_10mb",
            nameKey = "os_preset_email_10mb",
            format = ExportFormat.PDF,
            maxBytes = 10L * 1024 * 1024,
            spec = ExportSpec(format = ExportFormat.PDF, quality = 92),
        ),
        Preset(
            id = "print_quality",
            nameKey = "os_preset_print_quality",
            format = ExportFormat.PDF,
            // No cap: a print job wants every pixel, and a cap here would be a trap.
            maxBytes = null,
            spec = ExportSpec(format = ExportFormat.PDF, quality = 96),
        ),
        Preset(
            id = "images_zip",
            nameKey = "os_preset_images_zip",
            format = ExportFormat.ZIP,
            maxBytes = null,
            spec = ExportSpec(format = ExportFormat.ZIP),
        ),
        Preset(
            id = "searchable_text",
            nameKey = "os_preset_searchable_text",
            format = ExportFormat.PDF,
            maxBytes = null,
            // The preset whose point is the text layer rather than the image.
            spec = ExportSpec(format = ExportFormat.PDF, quality = 80, includeTextLayer = true),
        ),
    )

    /** The preset a format defaults to, so the share sheet can select something sensible. */
    fun defaultFor(format: ExportFormat): Preset =
        builtIn().firstOrNull { it.format == format } ?: builtIn().first()

    /** Only the presets that produce a given format, in the order the sheet shows them. */
    fun forFormat(format: ExportFormat): List<Preset> = builtIn().filter { it.format == format }

    /** A human-readable size for a cap, for the preset's own subtitle. */
    fun describeCap(maxBytes: Long?): String {
        if (maxBytes == null) return "no limit"
        val megabytes = maxBytes.toDouble() / (1024 * 1024)
        return if (abs(megabytes - megabytes.roundToInt()) < 0.05) {
            "${megabytes.roundToInt()} MB"
        } else {
            String.format(java.util.Locale.US, "%.1f MB", megabytes)
        }
    }
}

/** The model of how big an export comes out, without building it: bytes follow pixels, and quality roughly cubed. */
object SizeModel {
    /**
     * What a preset is likely to come to for this document (M1 1.11-09): the current export's real size moved by the model
     * above, and never more than the preset's own cap, which the search would meet or say it missed.
     */
    fun predict(current: ExportSpec, currentBytes: Long, preset: ExportPresets.Preset): Long {
        val guess = estimate(current, preset.spec, currentBytes)
        return preset.maxBytes?.let { minOf(it, guess) } ?: guess
    }

    fun estimate(base: ExportSpec, spec: ExportSpec, knownBytes: Long): Long {
        if (base.maxLongEdgePx <= 0) return knownBytes
        val pixelRatio = (spec.maxLongEdgePx.toDouble() / base.maxLongEdgePx).let { it * it }
        val qualityRatio = qualityFactor(spec.quality) / qualityFactor(base.quality)
        val oneBitRatio = if (spec.oneBit && !base.oneBit) BILEVEL_RATIO else 1.0
        return (knownBytes * pixelRatio * qualityRatio * oneBitRatio).toLong().coerceAtLeast(1L)
    }

    /**
     * A JPEG's size against its quality setting.
     *
     * Fitted to the shape encoders actually have: roughly flat above 90, steeply falling below 60. The
     * constants are a curve fit rather than a derivation, and they are the one place in this class where
     * a number is a guess - which is why the search verifies rather than trusts.
     */
    private fun qualityFactor(quality: Int): Double {
        val q = quality.coerceIn(1, 100) / 100.0
        return 0.06 + 1.5 * q * q * q
    }

    /** How much smaller a bilevel page is than the same page in colour. */
    private const val BILEVEL_RATIO = 0.22
}
