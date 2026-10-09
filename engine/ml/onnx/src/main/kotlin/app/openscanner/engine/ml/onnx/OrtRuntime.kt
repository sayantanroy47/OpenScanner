// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.EngineMemory
import app.openscanner.core.common.TierPolicy

/**
 * The one place ONNX Runtime is configured (M1 1.3-05, D4).
 *
 * Every model engine asks this class for a session instead of building its own, so thread counts, graph
 * optimisation and memory release are decided once. A session is cached by model id, opened only after the
 * file's hash has been checked, and given back when the platform asks for memory.
 *
 * ## The thread policy
 *
 * A camera preview already uses the big cores for the GPU compositor and the ISP's callbacks, and an analysis
 * model that takes every core makes the preview itself stutter - which is the thing detection exists to
 * improve. Lite devices get one thread, standard two, flagships three; the numbers are the starting point for
 * spike S4's measurement and live here so that changing them is one edit.
 *
 * ## Why release rather than close
 *
 * Under `TRIM_MEMORY_RUNNING_LOW` and worse the sessions are closed and the cache emptied, and the next
 * request reopens from the (small) model file. A model is megabytes and loads in tens of milliseconds, so
 * giving it back is cheap and keeping it under pressure is how a background process gets killed.
 */
class OrtRuntime(
    private val tier: DeviceTier,
    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment("openscanner"),
) : EngineMemory.Releasable {
    private val sessions = HashMap<String, OrtSession>()
    private val registration = EngineMemory.register(this)

    /** The environment tensors are created in. */
    val env: OrtEnvironment get() = environment

    /** Whether a model fed a new shape each time keeps the memory it allocated (the arena); a Lite phone does not (M1 1.24). */
    val keepsArena: Boolean get() = TierPolicy.of(tier).modelArena

    /** The intra-op thread count for [tier]; exposed so a test can assert the policy. */
    val intraOpThreads: Int
        get() = when (tier) {
            DeviceTier.T0_LITE -> 1
            DeviceTier.T1_STANDARD -> 2
            DeviceTier.T2_FLAGSHIP -> 3
        }

    /**
     * The session for [spec], opened from [readBytes] on first use.
     *
     * @throws ModelIntegrityException when the file does not hash to [ModelSpec.sha256]
     */
    @Synchronized
    fun session(spec: ModelSpec, readBytes: () -> ByteArray, variableShapes: Boolean = false): OrtSession {
        sessions[spec.id]?.let { return it }
        val bytes = spec.verified(readBytes())
        val options = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(intraOpThreads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(
                if (keepsArena) {
                    OrtSession.SessionOptions.OptLevel.ALL_OPT
                } else {
                    OrtSession.SessionOptions.OptLevel.BASIC_OPT
                },
            )
            // The camera model runs at 10-15 Hz on a fixed shape: the memory pattern is worth planning once. A model that is
            // fed a different shape for every page (the text detector, the recogniser) would have a pattern planned and kept
            // for each of them, which is memory that grows with the pages and is never used twice (M1 1.24).
            options.setMemoryPatternOptimization(!variableShapes)
            if (variableShapes && !keepsArena) options.setCPUArenaAllocator(false)
            environment.createSession(bytes, options)
        }
        sessions[spec.id] = options
        return options
    }

    /** How many sessions are open; for tests and the diagnostics screen. */
    @get:Synchronized
    val openSessions: Int get() = sessions.size

    @Synchronized
    override fun release(level: Int) {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }

    /** Closes everything and leaves the registry. */
    @Synchronized
    fun close() {
        release(0)
        registration.unregister()
    }
}
