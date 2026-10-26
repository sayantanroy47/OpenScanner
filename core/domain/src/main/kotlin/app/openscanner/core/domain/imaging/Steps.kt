// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.filter.AutoEnhance
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageFit
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.ImageOps

/**
 * The straighten step (FR-EDT-001, FR-EDT-002).
 *
 * It runs when the recipe's crop is not the full frame, which is the recipe's own record of whether
 * the page was cropped. A full-frame crop is a no-op rather than a re-encode, so a page the user never
 * touched is never recompressed - which matters because a re-encode costs a generation of quality for
 * no visible benefit.
 */
class WarpStep(
    private val ops: ImageOps,
    private val outWidthPx: Int = DEFAULT_OUT_WIDTH,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val quad = input.recipe.quad ?: Quad.FULL
        if (quad.isFullFrame()) {
            return OsResult.success(
                StepOutput(input.jpeg, 0, 0, mapOf(EngineVersions.WARP to ops.engineVersion)),
            )
        }
        val width = if (input.preview) (outWidthPx * PREVIEW_SCALE).toInt() else outWidthPx
        val result = ops.warp(input.jpeg, quad, width)
        return OsResult.success(
            StepOutput(result.jpeg, result.widthPx, result.heightPx, mapOf(EngineVersions.WARP to ops.engineVersion)),
        )
    }

    private companion object {
        const val ID = "warp"
        const val DEFAULT_OUT_WIDTH = 2480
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
        if (degrees % FULL_TURN == 0 && tilt == 0f) return OsResult.success(StepOutput(input.jpeg, 0, 0))
        var current = if (degrees % FULL_TURN == 0) null else ops.rotate(input.jpeg, degrees)
        if (tilt != 0f) current = ops.straighten(current?.jpeg ?: input.jpeg, tilt)
        val result = current ?: return OsResult.success(StepOutput(input.jpeg, 0, 0))
        return OsResult.success(
            StepOutput(result.jpeg, result.widthPx, result.heightPx, mapOf(EngineVersions.ROTATE to ops.engineVersion)),
        )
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
            val analysis = ops.analyse(input.jpeg)
            val count = analysis.width * analysis.height
            if (count > 0) {
                val stats = AutoEnhance.statsOf(analysis.width, analysis.height, analysis.luminance)
                val chosen = AutoEnhance.enhanceFor(stats)
                val colourful = AutoEnhance.isColourful(analysis.uChroma, analysis.vChroma, count)
                val filterId = if (colourful &&
                    chosen.filterId in MONOCHROME
                )
                    FilterIds.MAGIC_COLOR
                else
                    chosen.filterId
                // Every filter Auto picks already flattens the light and sets the levels, so the brightness and contrast the
                // raw photo's histogram asks for are not added on top: stacked on a page that is already white they clipped
                // the paper and burnt out the print. Only what the user set is applied.
                val result = ops.applyFilter(input.jpeg, recipeFilter.copy(id = filterId), adjust)
                return OsResult.success(
                    StepOutput(result.jpeg, result.widthPx, result.heightPx, engines + (AUTO_KEY to filterId)),
                )
            }
        }
        if (adjust.isDefault && recipeFilter.isDefault) {
            return OsResult.success(StepOutput(input.jpeg, 0, 0, engines))
        }
        val result = ops.applyFilter(input.jpeg, recipeFilter, adjust)
        return OsResult.success(StepOutput(result.jpeg, result.widthPx, result.heightPx, engines))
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
            return OsResult.success(StepOutput(input.jpeg, 0, 0))
        }
        val result = ops.compose(input.jpeg, pageSize)
        return OsResult.success(
            StepOutput(
                result.jpeg,
                result.widthPx,
                result.heightPx,
                mapOf(EngineVersions.COMPOSE to ops.engineVersion),
            ),
        )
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
