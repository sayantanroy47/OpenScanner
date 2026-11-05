// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.ops.RecipeOpStep
import app.openscanner.engine.imaging.EncodedPixels
import app.openscanner.engine.imaging.HANDOFF_QUALITY
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PagePixels
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * One step of the render pipeline (ADR-0014 `PipelineStep`).
 *
 * A step is a named transform with a flag, so the pipeline's output is reproducible from the recipe
 * plus the set of enabled steps and a step that has no model yet can be switched off rather than
 * faked. That is the whole reason the seam exists: `ml_enhance` and `ocr` are steps whose models are
 * downloads, and a build without them produces a different - but still correct - render rather than a
 * broken one (ARD 7.4: the cache key names the engine versions that produced it).
 *
 * A step works on the page's pixels ([StepInput.pixels]) and hands pixels on ([StepOutput.pixels]); the render is encoded
 * once, at the end, by [EncodeStep] (A2-D05). A step that only reads bytes may still read [StepInput.jpeg] and return bytes.
 */
interface PipelineStep {
    /** Stable id, used in the recipe's engine list and in the diagnostics screen. */
    val id: String

    /** False when this build cannot run the step: no model, no native library, a missing dependency. */
    val isAvailable: Boolean get() = true

    /**
     * @param input the picture as the previous step left it.
     * @return the next picture, or the input's own picture (or bytes) unchanged when the step has nothing to do. A step never
     *   closes the picture it is given: [RenderPipeline.run] does, once the next one exists.
     */
    suspend fun process(input: StepInput): OsResult<StepOutput>
}

/** What a step receives. */
class StepInput(
    /** The picture as the previous step left it: still encoded at the start of a render, held as pixels after a step changed it. */
    val pixels: PagePixels,
    val page: app.openscanner.core.model.Page,
    val recipe: app.openscanner.core.model.Recipe,
    /** True when the step is being run to produce a preview rather than a full render. */
    val preview: Boolean = false,
) {
    constructor(
        jpeg: ByteArray,
        page: app.openscanner.core.model.Page,
        recipe: app.openscanner.core.model.Recipe,
        preview: Boolean = false,
    ) : this(EncodedPixels(jpeg), page, recipe, preview)

    private var bytes: ByteArray? = (pixels as? EncodedPixels)?.jpeg

    /**
     * The picture as JPEG bytes, for a step that reads bytes and cannot take [pixels] (none of the built-in steps). A
     * picture still encoded is its own bytes; one held as pixels is encoded once, near-losslessly ([HANDOFF_QUALITY]), the first
     * time this is read, and only then. Empty when it cannot be encoded.
     */
    val jpeg: ByteArray
        get() = bytes ?: (pixels.encode(HANDOFF_QUALITY) ?: ByteArray(0)).also { bytes = it }

    /** True when [candidate] is this input's own bytes handed back: the step changed nothing. */
    internal fun isOwnBytes(candidate: ByteArray): Boolean = bytes != null && candidate === bytes
}

/** What a step produced, with the engine versions it used. */
class StepOutput(
    /** The next picture: new pixels, the input's own picture when nothing changed, or bytes from a step that works on bytes. */
    val pixels: PagePixels,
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
    /** Bytes, from a step that works on bytes or from [RenderPipeline.run]. A width or height of 0 means "the size it was". */
    constructor(
        jpeg: ByteArray,
        widthPx: Int,
        heightPx: Int,
        engines: Map<String, String> = emptyMap(),
        failedSteps: List<String> = emptyList(),
    ) : this(EncodedPixels(jpeg, widthPx, heightPx), widthPx, heightPx, engines, failedSteps)

    /** Pixels from a pixel operation, at the size they have. */
    constructor(pixels: PagePixels, engines: Map<String, String> = emptyMap()) :
        this(pixels, pixels.widthPx, pixels.heightPx, engines)

    /**
     * The output's bytes. Only an encoded output has them: a step's pixels are encoded once, by [RenderPipeline.run], and
     * reading this on pixels is a mistake in the caller rather than a reason to encode a second time.
     */
    val jpeg: ByteArray
        get() = checkNotNull((pixels as? EncodedPixels)?.jpeg) { "a step's pixels are encoded by RenderPipeline.run" }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StepOutput) return false
        val mine = (pixels as? EncodedPixels)?.jpeg
        val theirs = (other.pixels as? EncodedPixels)?.jpeg
        val samePicture = if (mine != null && theirs != null) mine.contentEquals(theirs) else pixels === other.pixels
        return samePicture &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            engines == other.engines
    }

    override fun hashCode(): Int {
        var result = (pixels as? EncodedPixels)?.jpeg?.contentHashCode() ?: System.identityHashCode(pixels)
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + engines.hashCode()
        return result
    }
}

/**
 * The last stage of every render (A2-D05): the page's pixels, encoded once, at [quality].
 *
 * Every step before it hands the picture on in memory, so the render loses one JPEG generation, here, and not one per step:
 * on ten real pages a turned and filtered page kept 5.7 dB more than when each step wrote its own JPEG (audit X8c). A picture
 * that is still encoded - nothing changed it, or a byte step made it - is already a JPEG and goes out as it is.
 */
class EncodeStep(quality: Int = ImageOps.RENDER_QUALITY) {
    val quality: Int = quality.coerceIn(1, MAX_QUALITY)

    /** The encoded picture, or null when it could not be encoded (a full heap, a recycled bitmap). */
    fun encode(pixels: PagePixels): ByteArray? = pixels.encode(quality)

    private companion object {
        const val MAX_QUALITY = 100
    }
}

/**
 * The pipeline, assembled (ARD 8).
 *
 * Order is fixed and deliberate: straighten, then adjust, then compose onto paper, then encode. Doing
 * them in any other order changes the result - a filter applied before a warp would be resampled, and
 * a composition applied before a filter would leave the paper white while the page went grey - so the
 * order lives here rather than in the caller. Encoding is not one of [steps]: it is always last, once ([EncodeStep]).
 */
class RenderPipeline(
    private val steps: List<PipelineStep>,
    /**
     * How many renders may hold a page's pixels at once. A render keeps its picture in memory from the first step that changes
     * it to the encode, so without a bound every render waiting for the imaging engine would hold a page-sized bitmap while it
     * waited. The app passes the tier's worker parallelism, the same bound the engine's own operations have.
     */
    rendersAtOnce: Int = DEFAULT_RENDERS_AT_ONCE,
) {
    private val holding = Semaphore(rendersAtOnce.coerceAtLeast(1))

    /** The steps that will actually run, in order. */
    fun activeSteps(): List<PipelineStep> = steps.filter { it.isAvailable }

    /** The engine versions of the recipe operations [recipe] will run, for the render key (M1 1.17-01). */
    fun opVersions(recipe: app.openscanner.core.model.Recipe): Map<String, String> =
        steps.filterIsInstance<RecipeOpStep>()
            .fold(emptyMap()) { all, step -> all + step.versionsFor(recipe) }

    /** The engine version map for a recipe: what the render cache key is built from (ARD 7.4). */
    fun engineMap(): Map<String, String> = activeSteps().associate { step -> step.id to step.id }

    /**
     * Runs every available step in order, then [EncodeStep] at [quality].
     *
     * A step that fails is skipped rather than fatal: a render that lost its enhance pass is still a
     * usable scan, and refusing to show the page because one optional step threw would be worse than
     * the missing enhancement.
     *
     * The result is always bytes. When no step changed the picture it is [input]'s own bytes, the same array, which is how a
     * caller knows the render is the original. Every picture made on the way is closed before this returns, on every path; the
     * picture [input] carries is the caller's and is not closed here.
     */
    suspend fun run(input: StepInput, quality: Int = ImageOps.RENDER_QUALITY): StepOutput = holding.withPermit {
        val opened = input.pixels
        var current: PagePixels = opened
        var width = opened.widthPx
        var height = opened.heightPx
        var engines = emptyMap<String, String>()
        val failed = ArrayList<String>()
        try {
            for (step in activeSteps()) {
                // The recipe operations with nothing to run are skipped: they would only hand the picture on unchanged.
                if (step is RecipeOpStep && step.versionsFor(input.recipe).isEmpty()) continue
                val stepInput = StepInput(current, input.page, input.recipe, input.preview)
                val result = step.process(stepInput)
                if (!result.isSuccess) {
                    failed += step.id
                    continue
                }
                val output = result.getOrNull() ?: continue
                engines = engines + output.engines
                val next = output.pixels
                val unchanged = next === current || (next is EncodedPixels && stepInput.isOwnBytes(next.jpeg))
                if (unchanged) continue
                // A step that changed nothing reports 0 x 0; the picture is then still the size the step before made it.
                // Taking its 0 x 0 lost the size of a crop or a turn, and the page was later drawn at the photo's shape.
                if (output.widthPx > 0 && output.heightPx > 0) {
                    width = output.widthPx
                    height = output.heightPx
                }
                if (current !== opened) current.close()
                current = next
            }
            if (current === opened && opened is EncodedPixels) {
                return@withPermit StepOutput(opened.jpeg, width, height, engines, failed)
            }
            val encoded = EncodeStep(quality).encode(current)
            if (encoded == null) {
                // The encode is the one step that cannot be skipped: without it there is no render, only the original, which
                // is not what the key names. Reported as failed, so nothing is cached under the key and the next run tries again.
                val original = (opened as? EncodedPixels)?.jpeg ?: ByteArray(0)
                return@withPermit StepOutput(original, opened.widthPx, opened.heightPx, engines, failed + ENCODE_ID)
            }
            StepOutput(encoded, width, height, engines, failed)
        } finally {
            if (current !== opened) current.close()
        }
    }

    companion object {
        /** The id [StepOutput.failedSteps] names when the final encode failed. */
        const val ENCODE_ID = "encode"

        /** The engine's own default bound on pixel operations at once (AndroidImageOps). */
        private const val DEFAULT_RENDERS_AT_ONCE = 2
    }
}
