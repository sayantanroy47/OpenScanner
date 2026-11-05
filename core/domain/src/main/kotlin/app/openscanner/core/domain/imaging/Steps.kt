// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.filter.AutoEnhance
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageFit
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.RenderSize

/**
 * The straighten step (FR-EDT-001, FR-EDT-002).
 *
 * It runs when the recipe's crop is not the full frame, which is the recipe's own record of whether
 * the page was cropped. A full-frame crop is a no-op, so a page the user never touched is never decoded or
 * recompressed. The straightened page is handed to the next step as pixels, not as a JPEG (A2-D05).
 *
 * The page is drawn at the resolution it has in the photograph and never enlarged ([RenderSize.native]): a fixed 2,480-pixel
 * width enlarged most pages and gave a sideways A4 less detail than an upright one.
 */
class WarpStep(
    private val ops: ImageOps,
    /** The most the page's short edge is drawn at; the page is otherwise drawn at its own resolution (A2-D04). */
    private val maxShortEdgePx: Int = RenderSize.MAX_SHORT_EDGE,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val quad = input.recipe.quad ?: Quad.FULL
        val engines = mapOf(EngineVersions.WARP to ops.engineVersion)
        if (quad.isFullFrame()) return OsResult.success(StepOutput(input.pixels, engines))
        val result = ops.warpNative(
            input.pixels,
            quad,
            maxShortEdgePx,
            if (input.preview) PREVIEW_SCALE else 1f,
            // The camera's focal length, recorded at the shutter, gives the page its true shape (S1-C05); null guesses it.
            focalOfLongEdge = input.recipe.focalOfLongEdge,
        )
        return OsResult.success(StepOutput(result, engines))
    }

    private companion object {
        const val ID = "warp"
        const val PREVIEW_SCALE = 0.4f
    }
}

/**
 * The rotate step (FR-EDT-003): the recipe's quarter turns, made real in the render.
 *
 * The recipe has always carried a rotation and the review screen has always let the user change it, but nothing in the
 * pipeline read it, so the button moved a number and the page never turned. It runs after the warp, so the crop is
 * made on the page as photographed and the turn is applied to the straightened result.
 */
class RotateStep(
    private val ops: ImageOps,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val degrees = input.recipe.rotation
        val tilt = input.recipe.straighten
        if (degrees % FULL_TURN == 0 && tilt == 0f) return OsResult.success(StepOutput(input.pixels))
        val turned = if (degrees % FULL_TURN == 0) input.pixels else ops.rotate(input.pixels, degrees)
        // The turn and the tilt are two operations but one step: the turned picture is closed as soon as the tilted one exists,
        // and when the tilt throws, so it is not left behind. A tilt with nothing to do hands the turned picture back, and that
        // one is the step's result, not closed.
        val result = if (tilt == 0f) {
            turned
        } else {
            val tilted = try {
                ops.straighten(turned, tilt)
            } catch (failure: Throwable) {
                if (turned !== input.pixels) turned.close()
                throw failure
            }
            if (tilted !== turned && turned !== input.pixels) turned.close()
            tilted
        }
        if (result === input.pixels) return OsResult.success(StepOutput(input.pixels))
        return OsResult.success(StepOutput(result, mapOf(EngineVersions.ROTATE to ops.engineVersion)))
    }

    private companion object {
        const val ID = "rotate"
        const val FULL_TURN = 360
    }
}

/**
 * The adjust and filter step (FR-EDT-003, FR-EDT-004, M1 1.6-03).
 *
 * `Auto` is a decision, made per page, and this is where it is made: the page is looked at once at a small size, its
 * histogram says what kind of page it is, and the filter and adjustments that suit it are used for this render. The
 * choice is **recorded in the step's output** under `auto`, so the review screen can say "Auto (Receipt)" instead of
 * leaving the user to guess what Auto did. A page with colour in it keeps its colour: black-and-white is only ever
 * chosen for a page that has none, because a coloured stamp is part of the document.
 *
 * What the user sets always wins over what Auto would set: Auto fills in sliders the user has not touched.
 */
class FilterStep(
    private val ops: ImageOps,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val recipeFilter = input.recipe.filter
        val adjust = input.recipe.adjust
        val engines = mapOf(EngineVersions.FILTERS to ops.engineVersion)
        if (recipeFilter.id == FilterIds.AUTO) {
            val analysis = ops.analyse(input.pixels)
            val count = analysis.width * analysis.height
            if (count > 0) {
                val stats = AutoEnhance.statsOf(analysis.width, analysis.height, analysis.luminance)
                val colourful = AutoEnhance.isColourful(analysis.uChroma, analysis.vChroma, count)
                val chosen = AutoEnhance.enhanceFor(stats, colourful, AutoEnhance.isStrip(analysis.width, analysis.height))
                val filterId = if (colourful &&
                    chosen.filterId in MONOCHROME
                )
                    FilterIds.MAGIC_COLOR
                else
                    chosen.filterId
                // Every filter Auto picks already flattens the light and sets the levels, so the brightness and contrast the
                // raw photo's histogram asks for are not added on top: stacked on a page that is already white they clipped
                // the paper and burnt out the print. Only what the user set is applied.
                val result = ops.applyFilter(input.pixels, recipeFilter.copy(id = filterId), adjust)
                return OsResult.success(StepOutput(result, engines + (AUTO_KEY to filterId)))
            }
        }
        if (adjust.isDefault && recipeFilter.isDefault) {
            return OsResult.success(StepOutput(input.pixels, engines))
        }
        val result = ops.applyFilter(input.pixels, recipeFilter, adjust)
        return OsResult.success(StepOutput(result, engines))
    }

    companion object {
        private const val ID = "filter"

        /** The key under which the step reports which concrete filter `Auto` picked. */
        const val AUTO_KEY = "auto"

        /** The filters that throw colour away; Auto does not pick one for a page that has some. */
        private val MONOCHROME = setOf(FilterIds.BLACK_AND_WHITE, FilterIds.RECEIPT, FilterIds.GRAYSCALE)
    }
}

/** The compose step (FR-EDT-006): paper, margin and fit. */
class ComposeStep(
    private val ops: ImageOps,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val pageSize = input.recipe.pageSize
        if (pageSize.isDefault) {
            return OsResult.success(StepOutput(input.pixels))
        }
        val result = ops.compose(input.pixels, pageSize)
        return OsResult.success(StepOutput(result, mapOf(EngineVersions.COMPOSE to ops.engineVersion)))
    }

    private companion object {
        const val ID = "compose"
    }
}

/** True when a quad is the whole frame, so cropping it would change nothing. */
internal fun Quad.isFullFrame(tolerance: Float = 0.004f): Boolean =
    kotlin.math.abs(topLeft.x) < tolerance && kotlin.math.abs(topLeft.y) < tolerance &&
        kotlin.math.abs(topRight.x - 1f) < tolerance && kotlin.math.abs(topRight.y) < tolerance &&
        kotlin.math.abs(bottomRight.x - 1f) < tolerance && kotlin.math.abs(bottomRight.y - 1f) < tolerance &&
        kotlin.math.abs(bottomLeft.x) < tolerance && kotlin.math.abs(bottomLeft.y - 1f) < tolerance

/** The default paper geometry a render targets, exposed so a test can pin it. */
internal val defaultPageFit: PageFit = PageFit.CONTAIN
