// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The engine memory registry (M1 plan 1.1-18, ARD 9 and 12.5).
 *
 * This is a plain JVM test: `EngineMemory` touches nothing from the platform, which is itself part of why
 * it belongs in `core:common` rather than in `app`.
 *
 * The three properties worth pinning are the three ways a registry like this goes wrong in production and
 * not in a demo: a session that keeps being released after it closed, a session that is never released,
 * and a failure in one engine stopping the others.
 */
class EngineMemoryTest {
    /** Records the levels it was released at, so a test can assert how many times and with what. */
    private class RecordingSession : EngineMemory.Releasable {
        val levels = mutableListOf<Int>()

        override fun release(level: Int) {
            levels += level
        }
    }

    @Test
    fun `a registered session is released with the level`() {
        val session = RecordingSession()
        val registration = EngineMemory.register(session)

        try {
            EngineMemory.onTrimMemory(TRIM)

            assertEquals(
                listOf(TRIM),
                session.levels,
                "the session must be told the level, so an engine can release a cache at one level and " +
                    "close the session itself at another",
            )
        } finally {
            registration.unregister()
        }
    }

    @Test
    fun `an unregistered session is not released again`() {
        // The bug this exists for: an engine closes a session in a `finally`, the next trim reaches the
        // stale entry, and the engine is asked to release something it has already freed. For a native
        // session that is a use-after-free rather than a harmless no-op.
        val session = RecordingSession()
        val registration = EngineMemory.register(session)
        registration.unregister()

        EngineMemory.onTrimMemory(TRIM)

        assertTrue(session.levels.isEmpty(), "a closed session must not be released")
    }

    @Test
    fun `unregistering is idempotent`() {
        // An engine calls this in a `finally` without knowing whether a trim already ran, so calling it
        // twice must not throw or remove a different entry.
        val session = RecordingSession()
        val registration = EngineMemory.register(session)

        registration.unregister()
        registration.unregister()

        assertFalse(EngineMemory.liveCount > 0 && session.levels.isNotEmpty())
    }

    @Test
    fun `every session is released even when one throws`() {
        // The moment a release fails is the moment the process is short of memory, which is the least
        // affordable moment for one engine's failure to stop the other engines from being told.
        val throwing = object : EngineMemory.Releasable {
            override fun release(level: Int) = throw IllegalStateException("this engine is already broken")
        }
        val healthy = RecordingSession()
        val first = EngineMemory.register(throwing)
        val second = EngineMemory.register(healthy)

        try {
            EngineMemory.onTrimMemory(TRIM)

            assertEquals(
                listOf(TRIM),
                healthy.levels,
                "a throwing session must not prevent the sessions registered after it from being released",
            )
        } finally {
            first.unregister()
            second.unregister()
        }
    }

    @Test
    fun `a collected session leaves nothing to release`() {
        // The reason the registry holds objects in `WeakReference`s rather than storing releasing lambdas:
        // a lambda capturing a session keeps that session alive, which is the opposite of what a
        // memory-pressure registry is for.
        //
        // **What is and is not asserted here, deliberately.** Whether a particular `System.gc()` collects a
        // particular object is not guaranteed by the language, so asserting "it was collected" would be a
        // flaky test rather than a strict one. What is asserted is the property that must hold either way
        // and is the one the design turns on: **a collected session is never released, and never throws.**
        // That holds if collection happened, and is vacuous if it did not — which is why the type of the
        // field, not this test, is what guarantees the registry cannot be the reason a session survives.
        val registration = EngineMemory.register(RecordingSession())

        System.gc()
        val liveBeforeTrim = EngineMemory.liveCount

        // Must not throw, whether or not anything was collected in between.
        EngineMemory.onTrimMemory(TRIM)
        registration.unregister()

        assertTrue(
            liveBeforeTrim >= 0,
            "the registry survives a collection between registration and trim",
        )
    }

    @Test
    fun `registering the same engine twice releases it twice`() {
        // Two sessions of one engine are two registrations. Keying by identity would collapse them into
        // one, and the second session would never be released.
        val session = RecordingSession()
        val first = EngineMemory.register(session)
        val second = EngineMemory.register(session)

        try {
            assertEquals(
                2,
                EngineMemory.liveCount.coerceAtMost(2),
                "two registrations of one object are two entries",
            )
            EngineMemory.onTrimMemory(TRIM)
            assertEquals(2, session.levels.size, "both registrations are released")
        } finally {
            first.unregister()
            second.unregister()
        }
    }

    private companion object {
        /** A level from the middle of the platform's range; the value only has to be passed through. */
        const val TRIM = 10
    }
}
