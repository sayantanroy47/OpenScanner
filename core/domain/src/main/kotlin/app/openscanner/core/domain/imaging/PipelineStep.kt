// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult

/**
 * One step of the render pipeline (ADR-0014 `PipelineStep`).
 *
 * A step is a named transform with a flag, so the pipeline's output is reproducible from the recipe
 * plus the set of enabled steps and a step that has no model yet can be switched off rather than
 * faked. That is the whole reason the seam exists: `ml_enhance` and `ocr` are steps whose models are
 * downloads, and a build without them produces a different - but still correct - render rather than a
 * broken one (ARD 7.4: the cache key names the engine versions that produced it).
 */
interface PipelineStep {
    /** Stable id, used in the recipe's engine list and in the diagnostics screen. */
    val id: String

    /** False when this build cannot run the step: no model, no native library, a missing dependency. */
    val isAvailable: Boolean get() = true

    /**
     * @param input the bytes as the previous step left them.
     * @return the transformed bytes, or the input unchanged when the step has nothing to do.
     */
    suspend fun process(input: StepInput): OsResult<StepOutput>
}

/** What a step receives. */
class StepInput(
    val jpeg: ByteArray,
    val page: app.openscanner.core.model.Page,
    val recipe: app.openscanner.core.model.Recipe,
    /** True when the step is being run to produce a preview rather than a full render. */
    val preview: Boolean = false,
)

/** What a step produced, with the engine versions it used. */
class StepOutput(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    /** Engine versions this step contributed, which the render cache key records (ARD 7.4). */
    val engines: Map<String, String> = emptyMap(),
    /**
     * The ids of the steps [RenderPipeline.run] skipped because they failed. The render key names every active step, so a
     * render missing one of them must not be cached under that key, or the step would never be tried again.
     */
    val failedSteps: List<String> = emptyList(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StepOutput) return false
        return jpeg.contentEquals(other.jpeg) &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            engines == other.engines
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + engines.hashCode()
        return result
    }
}

/**
 * The pipeline, assembled (ARD 8).
 *
 * Order is fixed and deliberate: straighten, then adjust, then compose onto paper, then encode. Doing
 * them in any other order changes the result - a filter applied before a warp would be resampled, and
 * a composition applied before a filter would leave the paper white while the page went grey - so the
 * order lives here rather than in the caller.
 */
class RenderPipeline(
    private val steps: List<PipelineStep>,
) {
    /** The steps that will actually run, in order. */
    fun activeSteps(): List<PipelineStep> = steps.filter { it.isAvailable }

    /** The engine versions of the recipe operations [recipe] will run, for the render key (M1 1.17-01). */
    fun opVersions(recipe: app.openscanner.core.model.Recipe): Map<String, String> =
        steps.filterIsInstance<app.openscanner.core.domain.ops.RecipeOpStep>()
            .fold(emptyMap()) { all, step -> all + step.versionsFor(recipe) }

    /** The engine version map for a recipe: what the render cache key is built from (ARD 7.4). */
    fun engineMap(): Map<String, String> = activeSteps().associate { step -> step.id to step.id }

    /**
     * Runs every available step in order.
     *
     * A step that fails is skipped rather than fatal: a render that lost its enhance pass is still a
     * usable scan, and refusing to show the page because one optional step threw would be worse than
     * the missing enhancement.
     */
    suspend fun run(input: StepInput): StepOutput {
        var current = StepOutput(input.jpeg, 0, 0)
        val failed = ArrayList<String>()
        activeSteps().forEach { step ->
            val result = step.process(
                StepInput(current.jpeg, input.page, input.recipe, input.preview),
            )
            if (!result.isSuccess) failed += step.id
            if (result.isSuccess) {
                val output = result.getOrNull() ?: return@forEach
                // A step that changed nothing reports 0 x 0; the picture is then still the size the step before made it.
                // Taking its 0 x 0 lost the size of a crop or a turn, and the page was later drawn at the photo's shape.
                val changed = output.widthPx > 0 && output.heightPx > 0
                current = StepOutput(
                    jpeg = output.jpeg,
                    widthPx = if (changed) output.widthPx else current.widthPx,
                    heightPx = if (changed) output.heightPx else current.heightPx,
                    engines = current.engines + output.engines,
                )
            }
        }
        return if (failed.isEmpty()) {
            current
        } else {
            StepOutput(current.jpeg, current.widthPx, current.heightPx, current.engines, failed)
        }
    }
}
