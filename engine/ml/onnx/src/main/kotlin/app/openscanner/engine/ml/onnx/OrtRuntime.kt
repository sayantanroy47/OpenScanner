// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.EngineMemory
import app.openscanner.core.common.TierPolicy
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * The one place ONNX Runtime is configured (M1 1.3-05, D4).
 *
 * Every model engine asks this class for a session instead of building its own, so thread counts, graph
 * optimisation and memory release are decided once. A session is cached by model id and file hash, opened only
 * after the file's hash has been checked, and given back when the platform asks for memory.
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
 * Under `TRIM_MEMORY_RUNNING_LOW` and worse, and once the process is on the background list, the sessions are
 * closed and the cache emptied, and the next request reopens from the (small) model file. A model is megabytes
 * and loads in tens of milliseconds, so giving it back is cheap and keeping it under pressure is how a background
 * process gets killed. `UI_HIDDEN` and `RUNNING_MODERATE` keep them: leaving the screen for a moment is not memory
 * pressure, and reopening the detector on every return to the camera is visible.
 *
 * ## Why a trim never waits
 *
 * The platform delivers trims on the main thread, and closing a session that is running is not safe in ONNX
 * Runtime. A trim that arrives while a run is in flight therefore only marks the sessions for closing, and the
 * last run to finish closes them on its own thread.
 */
class OrtRuntime(
    private val tier: DeviceTier,
    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment("openscanner"),
) : EngineMemory.Releasable {
    /** Open sessions by model id, each with the hash of the file it was opened from. Guarded by [state]. */
    private val sessions = HashMap<String, Cached>()

    /** Sessions replaced by a newer file under the same id, closed once no run can be using them. Guarded by [state]. */
    private val retired = ArrayList<OrtSession>()

    /** Set by a trim that could not close at once because a run was in flight. Guarded by [state]. */
    private var closeAllPending = false

    /**
     * Guards [sessions], [retired] and [closeAllPending]. Every section under it is short, and no model is read or opened while it is
     * held: a trim is delivered on the main thread and takes this lock, so a load that held it would stall the main thread for as long
     * as the model took to read and create (A14-002).
     */
    private val state = Any()

    /**
     * One lock per model id, held by [session] while that model is read and opened. Two loads of the same model never race
     * (the second finds the first's session in the cache), and a load of one model never waits for another model's file.
     * Guarded by [state]; the trim path never takes these.
     */
    private val openingLocks = HashMap<String, Any>()

    /** Held for reading by [withSession] while a session runs and for writing while sessions are closed. */
    @PublishedApi
    internal val running = ReentrantReadWriteLock()

    private val registration = EngineMemory.register(this)

    private class Cached(val sha256: String, val session: OrtSession)

    /** The environment tensors are created in. */
    val env: OrtEnvironment get() = environment

    /** Whether a session keeps the memory its runs allocated (the arena) between runs; on a Lite phone none does (M1 1.24-02). */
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
     * A cached session is reused only when it was opened from a file with the same hash: a language pack updated
     * under the same id must run its new network, not the one the process loaded before the update.
     *
     * @throws ModelIntegrityException when the file does not hash to [ModelSpec.sha256]
     */
    fun session(spec: ModelSpec, readBytes: () -> ByteArray, variableShapes: Boolean = false): OrtSession {
        val hash = spec.sha256.lowercase()
        val lock = synchronized(state) { openingLocks.getOrPut(spec.id) { Any() } }
        synchronized(lock) {
            val cached = synchronized(state) { sessions[spec.id] }
            if (cached != null && cached.sha256 == hash) return cached.session
            if (cached != null) {
                // Another thread may be running the old file right now, so it is closed later, not here.
                synchronized(state) {
                    sessions.remove(spec.id)
                    retired += cached.session
                }
            }
            val bytes = spec.verified(readBytes())
            val session = OrtSession.SessionOptions().use { options ->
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
                // A Lite phone keeps no arena for any model: an arena holds the most a run ever needed for as long as the session
                // is open, and the page models opened by the pipeline stay open. Measured on the 2.5 GB emulator (DEFERRALS
                // 1.24-02), the shadow model held 137 MB, the page mask 38 MB and the orientation model 23 MB after a batch, while the
                // OCR models, already without one, held 17 MB between them.
                if (!keepsArena) options.setCPUArenaAllocator(false)
                environment.createSession(bytes, options)
            }
            synchronized(state) { sessions[spec.id] = Cached(hash, session) }
            return session
        }
    }

    /** How many sessions are open; for tests and the diagnostics screen. */
    val openSessions: Int get() = synchronized(state) { sessions.size }

    /**
     * Runs [block] on the session for [spec], opened from [readBytes] on first use. A session is closed only while no run
     * holds it: closing a session that is running is not safe in ONNX Runtime, and a memory trim is exactly when it would
     * happen, so a trim that finds a run in flight leaves the closing to the end of that run.
     */
    inline fun <T> withSession(
        spec: ModelSpec,
        noinline readBytes: () -> ByteArray,
        variableShapes: Boolean = false,
        block: (OrtSession) -> T,
    ): T {
        val reading = running.readLock()
        reading.lock()
        try {
            return block(session(spec, readBytes, variableShapes))
        } finally {
            reading.unlock()
            closePendingIfIdle()
        }
    }

    /**
     * Closes every session at the trim levels that mean real pressure, without waiting for a run in flight.
     *
     * Called on the main thread by the platform; the class notes say which levels close and why this never blocks.
     */
    override fun release(level: Int) {
        if (!closesSessionsAt(level)) return
        synchronized(state) { closeAllPending = true }
        closePendingIfIdle()
    }

    /**
     * Drops the session for [modelId], closing it once no run is using it. For a model that will not be asked for again, such
     * as a language pack the person removed: without this its native session stayed open until the next memory trim.
     */
    fun evict(modelId: String) {
        synchronized(state) { sessions.remove(modelId)?.let { retired += it.session } }
        closePendingIfIdle()
    }

    /**
     * Closes what a trim or a replaced file left pending, when no run holds a session.
     *
     * The write lock is only tried, never waited for: the thread here is either the trim's (the main thread) or the end
     * of a run, and neither may stall behind another run. Whichever run finishes last finds the lock free and closes.
     */
    @PublishedApi
    internal fun closePendingIfIdle() {
        if (!hasPending()) return
        val writing = running.writeLock()
        if (!writing.tryLock()) return
        try {
            closePending()
        } finally {
            writing.unlock()
        }
    }

    private fun hasPending(): Boolean = synchronized(state) { closeAllPending || retired.isNotEmpty() }

    /**
     * Takes what is due out of the registry under [state], then closes it outside the lock: a native close is not held under a lock
     * that a trim on the main thread also takes. Called only while no run holds a session (the caller holds the write lock).
     */
    private fun closePending() {
        val due = synchronized(state) {
            val taken = ArrayList<OrtSession>()
            if (closeAllPending) {
                sessions.values.mapTo(taken) { it.session }
                sessions.clear()
                closeAllPending = false
            }
            taken += retired
            retired.clear()
            taken
        }
        due.forEach { runCatching { it.close() } }
    }

    /** Closes everything and leaves the registry; waits for runs in flight, so it is not for the main thread. */
    fun close() {
        val writing = running.writeLock()
        writing.lock()
        try {
            synchronized(state) { closeAllPending = true }
            closePending()
        } finally {
            writing.unlock()
        }
        registration.unregister()
    }

    companion object {
        /**
         * Whether a trim at [level] closes the sessions: `RUNNING_LOW`, `RUNNING_CRITICAL`, and `BACKGROUND` and above.
         * `RUNNING_MODERATE` and `UI_HIDDEN` keep them (class notes).
         */
        fun closesSessionsAt(level: Int): Boolean =
            level == EngineMemory.TRIM_RUNNING_LOW ||
                level == EngineMemory.TRIM_CRITICAL ||
                level >= EngineMemory.TRIM_BACKGROUND
    }
}
