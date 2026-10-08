// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.model.EngineVersions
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
        if (degrees % FULL_TURN == 0) return OsResult.success(StepOutput(input.jpeg, 0, 0))
        val result = ops.rotate(input.jpeg, degrees)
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
 * The adjust and filter step (FR-EDT-003, FR-EDT-004).
 *
 * It runs whenever the recipe carries anything to apply. `auto` is deliberately not treated as a
 * filter here: the automatic enhancement is a decision made per page from its histogram, and it
 * belongs to Phase 7's `ml_enhance`-adjacent step. Claiming to have applied it while doing nothing
 * would be the worst of both.
 */
class FilterStep(
    private val ops: ImageOps,
) : PipelineStep {
    override val id: String = ID

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val filter = input.recipe.filter
        val adjust = input.recipe.adjust
        if (adjust.isDefault && filter.isDefault) {
            return OsResult.success(
                StepOutput(input.jpeg, 0, 0, mapOf(EngineVersions.FILTERS to ops.engineVersion)),
            )
        }
        val result = ops.applyFilter(input.jpeg, filter, adjust)
        return OsResult.success(
            StepOutput(
                result.jpeg,
                result.widthPx,
                result.heightPx,
                mapOf(EngineVersions.FILTERS to ops.engineVersion),
            ),
        )
    }

    private companion object {
        const val ID = "filter"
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
