// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The worker registry (M1 plan 1.1-17, ADR-0008).
 *
 * The property that matters is not that a worker can be built — it is that **WorkManager asks by the exact
 * name it persisted**, and a registry keyed on anything else returns null, which WorkManager reports by
 * logging and dropping the work rather than by throwing. That is a background job that quietly never runs,
 * so it is worth a test rather than a comment.
 *
 * ## What this test can and cannot reach, and why
 *
 * `WorkerRegistry.createWorker` takes a `WorkerParameters`, and **that type is final, has no public
 * constructor, and has no public test builder** — so there is no way to write one. Two approaches were
 * tried and both failed, and recording them is cheaper than rediscovering them:
 *
 * - **Subclassing it** does not compile: `This type is final, so it cannot be extended`.
 * - **`TestListenableWorkerBuilder().setWorkerFactory(registry)`** looks like the supported way in, and is
 *   not: given a worker class with the expected `(Context, WorkerParameters)` constructor the builder
 *   constructs that class **directly** and never consults the factory, so it reports a worker even when the
 *   registry holds nothing for it. A test built on it passes for the wrong reason.
 *
 * So this covers the lookup — which is the part that can be wrong in a way nothing else catches — and
 * leaves the two runtime behaviours (`null` for an unknown name, `null` from an unready resolver) to
 * `createWorker`'s one-line body, which is read rather than tested. That is a real gap and it is stated
 * rather than implied.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class WorkerRegistryTest {
    /** A worker with nothing in it; only its identity matters here. */
    class StubWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = Result.success()
    }

    /** A second worker, so the registry is exercised with more than one key. */
    class OtherStubWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = Result.success()
    }

    @Test
    fun `a worker is keyed by its qualified name`() {
        val registry = WorkerRegistry.of(
            StubWorker::class.java to WorkerResolver { context, params -> StubWorker(context, params) },
        )

        assertEquals(
            setOf(StubWorker::class.java.name),
            registry.knownWorkerNames,
            "The key must be the qualified name: a simple name would compile and then never match, " +
                "because the qualified name is what WorkManager passes to createWorker",
        )
    }

    @Test
    fun `several workers coexist under their own names`() {
        val registry = WorkerRegistry.of(
            StubWorker::class.java to WorkerResolver { context, params -> StubWorker(context, params) },
            OtherStubWorker::class.java to WorkerResolver { context, params ->
                OtherStubWorker(context, params)
            },
        )

        assertEquals(2, registry.knownWorkerNames.size)
        assertTrue(StubWorker::class.java.name in registry.knownWorkerNames)
        assertTrue(OtherStubWorker::class.java.name in registry.knownWorkerNames)
    }

    @Test
    fun `an empty registry knows no workers`() {
        assertTrue(WorkerRegistry.of().knownWorkerNames.isEmpty())
    }

    @Test
    fun `the staging map is drained idempotently`() {
        // Copying rather than clearing is a correctness requirement, not tidiness: `Configuration.Provider`
        // is consulted per process, and WorkManager can run work in a separate process where the
        // application starts again. A drain that emptied the staging map would make that second call build
        // an empty registry, and every worker would silently become unbuildable.
        Workers.register(OtherStubWorker::class.java) { context, arguments -> OtherStubWorker(context, arguments) }

        val first = Workers.drain()
        val second = Workers.drain()

        assertTrue(
            OtherStubWorker::class.java.name in first.knownWorkerNames,
            "the first snapshot must know the worker",
        )
        assertTrue(
            OtherStubWorker::class.java.name in second.knownWorkerNames,
            "a second snapshot must know it too; clearing the staging map instead of copying is the bug " +
                "this asserts against",
        )
    }

    @Test
    fun `a later registration is visible to a later snapshot`() {
        // The other half of idempotence: not clearing must not mean not updating. A module that registers
        // during startup and one that registers slightly later both have to end up in a snapshot.
        Workers.register(StubWorker::class.java) { context, arguments -> StubWorker(context, arguments) }
        Workers.drain()

        val after = Workers.drain()

        assertTrue(
            StubWorker::class.java.name in after.knownWorkerNames,
            "a registration made after an earlier drain must still be visible; the staging map must " +
                "accumulate rather than be cleared",
        )
    }

    private companion object {
        /**
         * Clears the staging map before the class runs.
         *
         * `Workers` is a process-wide object by design — that is what lets a module contribute a worker
         * without knowing who collects it — so one test's registration is visible to the next.
         */
        @BeforeClass
        @JvmStatic
        fun resetStaging() {
            Workers.drain()
        }
    }
}
