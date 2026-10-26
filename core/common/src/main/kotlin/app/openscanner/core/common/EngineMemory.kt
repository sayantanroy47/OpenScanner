// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import java.lang.ref.WeakReference

/**
 * The engine sessions that must be released under memory pressure (ARD 9, 12.5).
 *
 * ONNX Runtime sessions, OpenCV matrices and PDF documents own memory the Java heap does not account for,
 * so the platform's `onTrimMemory` is the only signal that they should let it go. An engine registers a
 * release callback when it opens a session and unregisters when it closes it; the application calls them
 * all when the system reports pressure.
 *
 * ## Why this lives in `core:common`
 *
 * It was `EngineSessions`, an `object` in `app/OpenScannerApplication.kt`. **Nothing could register with
 * it.** An engine module cannot depend on `app` — `app` is the composition root that depends on every
 * feature, so the dependency would run backwards and the module graph gate refuses it. The registry
 * therefore existed, was called on every trim, and was permanently empty; making it reachable is the whole
 * point of this move, not tidying.
 *
 * Every engine already depends on `core:common` for `OsResult` and `AppDispatchers`, so an engine can reach
 * this without a new dependency and without knowing who collects it — the same property `EntryInstaller`
 * and `Workers` give the shell and the job runner (ADR-0014).
 *
 * ## Why a handle rather than a bare callback
 *
 * [register] returns a [Registration]. A session that closes must be able to remove *its own* entry, and a
 * `release()` taking the callback would remove whichever entry happened to be equal to it — which for two
 * sessions of the same engine is the wrong one. The handle is the identity that makes closing exact.
 *
 * ## Why the registry holds the objects rather than a releasing lambda
 *
 * A lambda capturing a session keeps that session alive, which is the opposite of what a memory-pressure
 * registry is for. Holding the object in a `WeakReference` means the registry never keeps a session alive
 * on its own: if the session has already been collected there is nothing left to release, and the entry
 * goes with it.
 */
object EngineMemory {
    /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE`: the app is running and the system wants some memory back. */
    const val TRIM_MODERATE: Int = 5

    /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW`: the app is running and the device is low on memory. */
    const val TRIM_RUNNING_LOW: Int = 10

    /** `ComponentCallbacks2.TRIM_MEMORY_BACKGROUND`: the process is on the background list; higher levels are worse. */
    const val TRIM_BACKGROUND: Int = 40

    /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL`: the system is close to ending running processes. */
    const val TRIM_CRITICAL: Int = 15

    /** `ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN`: the app left the screen; nothing on it is being drawn. */
    const val TRIM_UI_HIDDEN: Int = 20

    private val sessions = mutableListOf<WeakReference<Releasable>>()

    /**
     * Registers a session, returning the handle its owner uses to unregister.
     *
     * Called by an engine when it opens a session. The caller **must** keep the handle and release it in a
     * `finally`, or a trim will reach a session the engine believes is closed.
     */
    fun register(session: Releasable): Registration {
        val reference = WeakReference(session)
        synchronized(sessions) { sessions += reference }
        return Registration(reference)
    }

    /**
     * Releases every live session.
     *
     * Called from `Application.onTrimMemory`. Each release is isolated: one engine throwing must not stop
     * the others from being told, because the reason they are all being called is that the process is short
     * of memory — the moment a failure is most likely and least affordable.
     *
     * Dead entries are pruned here rather than on a timer: a trim is exactly when the list should shrink,
     * and an engine that forgets to unregister costs one weak reference until then, not a leak.
     */
    fun onTrimMemory(level: Int) {
        val live = synchronized(sessions) {
            val alive = sessions.filter { it.get() != null }
            sessions.clear()
            sessions += alive
            alive.mapNotNull { it.get() }
        }
        live.forEach { session -> runCatching { session.release(level) } }
    }

    /** How many live sessions are registered; for the app's debug assertion and for tests. */
    val liveCount: Int get() = synchronized(sessions) { sessions.count { it.get() != null } }

    /**
     * A session that can give memory back.
     *
     * The callback receives the platform's trim level so an engine can react proportionally — releasing a
     * cache at `TRIM_MEMORY_RUNNING_LOW` and closing the session itself at
     * `TRIM_MEMORY_COMPLETE` — rather than being forced to choose one policy for every level.
     */
    fun interface Releasable {
        fun release(level: Int)
    }

    /** The handle [register] returns, and the only way to unregister exactly what was registered. */
    class Registration internal constructor(
        private val reference: WeakReference<Releasable>,
    ) {
        /**
         * Removes this session from the registry.
         *
         * Idempotent, so an engine can call it from a `finally` without checking whether a trim already
         * reached the session first.
         */
        fun unregister() {
            synchronized(sessions) { sessions.removeAll { it === reference } }
        }
    }
}
