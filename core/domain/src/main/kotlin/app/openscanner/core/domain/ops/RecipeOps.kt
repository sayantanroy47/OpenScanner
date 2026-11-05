// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeOp
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.imaging.PixelImagePixels
import kotlinx.coroutines.CancellationException

/**
 * One typed parameter of a recipe operation (M1 1.17-01).
 *
 * A recipe stores an operation's parameters as text (`RecipeOp.parameters`), so a build that does not know an operation
 * keeps it whole. Each operation says here what its parameters are, and [normalise] turns whatever text a recipe holds into a
 * value that is one of them: a missing parameter becomes its default, a number is clamped to its range, a word that is not
 * one of the choices becomes the default. A recipe edited by a newer or a stranger build therefore never reaches an
 * operation with a value it cannot use.
 */
sealed interface OpParam {
    val key: String

    /** The text to store for [raw] (null when the recipe did not have it). */
    fun normalise(raw: String?): String

    class FloatParam(override val key: String, val default: Float, val min: Float, val max: Float) : OpParam {
        override fun normalise(raw: String?): String =
            (raw?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default).coerceIn(min, max).toString()
    }

    class IntParam(override val key: String, val default: Int, val min: Int, val max: Int) : OpParam {
        override fun normalise(raw: String?): String {
            val text = raw?.trim()
            val value = text?.toIntOrNull() ?: text?.toFloatOrNull()?.toInt() ?: default
            return value.coerceIn(min, max).toString()
        }
    }

    class BoolParam(override val key: String, val default: Boolean) : OpParam {
        override fun normalise(raw: String?): String = when (raw?.trim()?.lowercase()) {
            "true", "1" -> "true"
            "false", "0" -> "false"
            else -> default.toString()
        }
    }

    /**
     * Text of a fixed alphabet and a bounded length, such as the eraser's paths. Text that is too long, or has a character
     * outside [pattern], is not repaired: it becomes empty, which every operation reads as "nothing to do".
     */
    class TextParam(override val key: String, val maxLength: Int, val pattern: Regex) : OpParam {
        override fun normalise(raw: String?): String =
            raw?.takeIf { it.length <= maxLength && pattern.matches(it) }.orEmpty()
    }

    class ChoiceParam(override val key: String, val choices: List<String>, val default: String) : OpParam {
        init {
            require(default in choices) { "$default is not one of $choices" }
        }

        override fun normalise(raw: String?): String = raw?.trim()?.takeIf { it in choices } ?: default
    }
}

/** What an operation is: its id, the version of its parameters, and the parameters it takes. */
class OpSchema(val id: String, val version: Int, val params: List<OpParam>) {
    init {
        require(params.map { it.key }.toSet().size == params.size) { "$id declares a parameter twice" }
    }

    /** [parameters] reduced to exactly this operation's parameters, each valid. Unknown keys are dropped. */
    fun normalise(parameters: Map<String, String>): Map<String, String> =
        params.associate { it.key to it.normalise(parameters[it.key]) }

    /** The recipe entry for this operation, with [parameters] normalised. */
    fun op(parameters: Map<String, String> = emptyMap()): RecipeOp = RecipeOp(id, version, normalise(parameters))
}

/** An operation's normalised parameters, read by key. */
class OpParameters(private val values: Map<String, String>) {
    fun float(key: String): Float = values.getValue(key).toFloat()

    fun int(key: String): Int = values.getValue(key).toInt()

    fun bool(key: String): Boolean = values.getValue(key).toBoolean()

    fun choice(key: String): String = values.getValue(key)

    fun text(key: String): String = values.getValue(key)
}

/** What an operation may know about the render it is part of. */
class OpContext(
    /** True for the small, fast render the editor shows while a slider moves: an operation may do less. */
    val preview: Boolean,
)

/**
 * Where in the render an operation runs (M1 1.19).
 *
 * Most operations work on the flattened page before it is turned, filtered and put on a sheet. The eraser works on what the
 * person was looking at when they drew, which is the render's last picture, so it runs [LATE]: the strokes mean the same pixels
 * they were drawn on.
 */
enum class OpStage { EARLY, LATE }

/** One kind of operation in a recipe: a schema, a version, and the arithmetic. */
interface RecipeOpHandler {
    val schema: OpSchema

    /** Before the page is turned and filtered ([OpStage.EARLY], the usual), or after it is finished ([OpStage.LATE]). */
    val stage: OpStage get() = OpStage.EARLY

    /** Changes whenever the arithmetic does, so a render made by the old arithmetic is not shown for the new. */
    val engineVersion: String

    /** [image] after the operation. May return [image] itself when there is nothing to do. */
    fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage
}

/** The operations this build knows, by id. */
class OpRegistry(handlers: List<RecipeOpHandler>) {
    private val byId: Map<String, RecipeOpHandler> = handlers.associateBy { it.schema.id }

    init {
        require(byId.size == handlers.size) { "Two operations share an id: ${handlers.map { it.schema.id }}" }
    }

    operator fun get(id: String): RecipeOpHandler? = byId[id]

    val ids: Set<String> get() = byId.keys
}

/**
 * The pipeline step that runs a recipe's operations (M1 1.17-01, ADR-0014).
 *
 * It is the first real consumer of `Recipe.ops`. The operations run in the order the recipe lists them, each on the picture
 * the one before made, between the warp and the rotation: they work on the flattened page, not on the photograph of the desk.
 *
 * - An operation this build has no handler for is **skipped**, and stays in the recipe untouched, so a document edited by a
 *   newer version keeps its edit and shows it again when opened there.
 * - An operation written by a **newer version of itself** (a higher `version` than the handler's schema) is skipped for the
 *   same reason: its parameters mean something this build cannot read.
 * - An operation that fails (it throws, or returns a picture of a different shape than it is allowed to) is skipped, and
 *   the render carries on. One bad operation does not make a page unrenderable.
 * - With no operation to run, the picture is not decoded and not re-encoded: the step costs nothing.
 * - The picture an operation makes is handed on as pixels ([PixelImagePixels]), not encoded: the render's last step encodes it once,
 *   like every other step (A2-D05).
 *
 * Each operation's [RecipeOpHandler.engineVersion] is part of the render key ([versionsFor]), so improving an operation
 * re-renders only the pages that use it.
 */
class RecipeOpStep(
    private val registry: OpRegistry,
    private val codec: PixelCodec,
    private val stage: OpStage = OpStage.EARLY,
) : PipelineStep {
    override val id: String = if (stage == OpStage.EARLY) ID else LATE_ID

    /** The operations of [recipe] this build will run, with their handlers, in order. */
    private fun runnable(recipe: Recipe): List<Pair<RecipeOp, RecipeOpHandler>> = recipe.ops.mapNotNull { op ->
        val handler = registry[op.op] ?: return@mapNotNull null
        if (handler.stage != stage || op.version > handler.schema.version) null else op to handler
    }

    /** `op:<id>` to its engine version, for each operation of [recipe] that will run, for the render key. */
    fun versionsFor(recipe: Recipe): Map<String, String> =
        runnable(recipe).associate { (op, handler) -> "$KEY_PREFIX${op.op}" to handler.engineVersion }

    override suspend fun process(input: StepInput): OsResult<StepOutput> {
        val toRun = runnable(input.recipe)
        if (toRun.isEmpty()) return OsResult.success(StepOutput(input.pixels, 0, 0))
        // A picture an earlier step left as pixels is read as it is; an encoded one is decoded. Either way nothing is encoded here:
        // the operations' picture goes on as pixels, and the render's last step is the one encode (A2-D05).
        var image = input.pixels.toPixelImage() ?: codec.decode(input.jpeg) ?: run {
            // The page's edits cannot be shown on a picture the codec cannot read (a CMYK JPEG kept as it was imported). The
            // page renders as it is; the log says why its edits are missing, rather than nothing saying anything.
            OsLog.w(TAG, "page picture could not be decoded; ${toRun.size} recipe operations not applied")
            return OsResult.success(StepOutput(input.pixels, 0, 0))
        }
        val context = OpContext(input.preview)
        val ran = LinkedHashMap<String, String>()
        for ((op, handler) in toRun) {
            val parameters = OpParameters(handler.schema.normalise(op.parameters))
            // An operation that fails is skipped. A cancellation is not a failed operation: it must reach the cancelled run. Nor is
            // running out of memory: the chip would stay lit over a page that did not change, so the render fails where the person
            // can see it instead.
            val result = runCatching { handler.apply(image, parameters, context) }
                .onFailure { if (it is CancellationException || it is OutOfMemoryError) throw it }
                .getOrNull() ?: continue
            image = result
            ran["$KEY_PREFIX${op.op}"] = handler.engineVersion
        }
        if (ran.isEmpty()) return OsResult.success(StepOutput(input.pixels, 0, 0))
        return OsResult.success(StepOutput(PixelImagePixels(image, codec), image.width, image.height, ran))
    }

    companion object {
        const val ID = "ops"
        const val LATE_ID = "ops_late"
        const val KEY_PREFIX = "op:"
        private const val TAG = "RecipeOps"
    }
}
