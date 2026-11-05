// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.engine.imaging.PageLighting
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.FloatBuffer

/**
 * The shadow model (SH1, `shadow_light_v1`, S6-D01): the page squashed to [SIZE] x [SIZE] RGB in, the page's lighting per
 * channel out on the same square, 1 = the best-lit paper. The colour looks lift the page by it (`NativeFilters.relight`)
 * before the classic lighting pass, so a hand's, a phone's or a book gutter's shadow leaves a colour scan (down to a
 * quarter of the light), while a dark printed design, which is ink and not lighting, keeps its tone.
 *
 * A page whose lighting has no dark part ([hasShadow]) gets no answer: the classic pass alone then makes exactly the page it
 * made before this model. Opened on first use; a file that fails its hash, or [MAX_TRANSIENT_FAILURES] failed runs in a row,
 * turn it off for the rest of the process, and the colour looks fall back to the classic pass.
 *
 * The last answer is kept: the review re-renders the same picture for every slider move, and the same input has the same
 * lighting.
 */
class MlShadowLight(
    /**
     * ONNX Runtime, asked for on the first page this model runs on: building the render pipeline (which the library's first
     * screen does on the main thread) must not load the native runtime (DF1, the cold-start ANR).
     */
    private val runtime: () -> OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = ShadowLightModel.SPEC,
    private val onUnavailable: (String) -> Unit = {},
) : PageLighting {
    @Volatile
    private var failed = false

    /** Runs that failed in a row; guarded by the instance lock. */
    private var consecutiveFailures = 0

    private var lastInput: FloatArray? = null
    private var lastAnswer: FloatArray? = null

    override val size: Int get() = SIZE

    val isAvailable: Boolean get() = !failed

    @Synchronized
    override fun lightingOf(input: FloatArray): FloatArray? {
        val raw = rawLighting(input) ?: return null
        return if (hasShadow(raw)) raw else null
    }

    /** The model's lighting of [input] whether or not it holds a shadow; null when the model cannot run. For the tests too. */
    @Synchronized
    fun rawLighting(input: FloatArray): FloatArray? {
        if (failed || input.size != PLANES * SIZE * SIZE) return null
        val known = lastInput
        if (known != null && known.contentEquals(input)) return lastAnswer?.copyOf()
        return try {
            val ort = runtime()
            val lighting = ort.withSession(spec, modelBytes) { session ->
                val shape = longArrayOf(1, PLANES.toLong(), SIZE.toLong(), SIZE.toLong())
                OnnxTensor.createTensor(ort.env, FloatBuffer.wrap(input), shape).use { tensor ->
                    session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                        val out = FloatArray(PLANES * SIZE * SIZE)
                        (result.get(OUTPUT_NAME).get() as OnnxTensor).floatBuffer.get(out)
                        out
                    }
                }
            }
            consecutiveFailures = 0
            lastInput = input.copyOf()
            lastAnswer = lighting
            lighting.copyOf()
        } catch (t: Throwable) {
            consecutiveFailures++
            if (t is ModelIntegrityException || consecutiveFailures >= MAX_TRANSIENT_FAILURES) {
                failed = true
                onUnavailable("${t.javaClass.simpleName}: ${t.message}")
            }
            null
        }
    }

    companion object {
        const val SIZE = 384
        const val MAX_TRANSIENT_FAILURES = 5

        /**
         * A lighting whose darkest 2 % is at least this bright has no shadow worth removing (measured, `audit3/SH1.md`): the
         * page is left to the classic pass, byte for byte as before the model.
         */
        const val NO_SHADOW_FLOOR = 0.75f

        private const val PLANES = 3
        private const val INPUT_NAME = "page"
        private const val OUTPUT_NAME = "lighting"
        private const val LOW_SHARE = 0.02f

        /**
         * True when the darkest [LOW_SHARE] of [lighting]'s luminance (sorted, the value at index floor(0.02 * (n - 1)), as
         * `tools/train/shadow_light/light.py` computes it) is below [NO_SHADOW_FLOOR].
         */
        fun hasShadow(lighting: FloatArray): Boolean = lowLight(lighting) < NO_SHADOW_FLOOR

        /** The luminance of [lighting] below which its darkest [LOW_SHARE] lies. */
        fun lowLight(lighting: FloatArray): Float {
            val plane = lighting.size / PLANES
            val luma = FloatArray(plane) { i ->
                0.299f * lighting[i] + 0.587f * lighting[plane + i] + 0.114f * lighting[2 * plane + i]
            }
            luma.sort()
            return luma[(LOW_SHARE * (plane - 1)).toInt()]
        }
    }
}

/** The shadow model the colour looks ship with (docs/models.md; trained by `tools/train/shadow_light/train.py`). */
object ShadowLightModel {
    const val ASSET_PATH = "models/shadow/shadow_light_v1.onnx"

    /** The hash of the shipped file; `MlShadowLightTest` fails if the asset and this value disagree. */
    val SPEC = ModelSpec(
        id = "shadow_light_v1",
        sha256 = "e10935e56b5821884f509fb90fe373fef04fd32e6121c54f83699b591c40095e",
    )
}
