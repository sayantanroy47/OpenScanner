// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher

/**
 * Dispatchers for a test (1.1-04).
 *
 * Every test that builds a component taking [AppDispatchers] had its own private copy of this class;
 * this is the one they now share, so a change to the contract fails in one place rather than seven.
 *
 * [StandardTestDispatcher] is the default because it is the honest one: work queued on it does not
 * run until the test advances virtual time, which is what makes "nothing happened yet" assertable.
 * Pass [eager] when a test's subject is the ordering of already-suspending work rather than the
 * timing, where an unconfined dispatcher keeps the test readable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatchers(
    eager: Boolean = false,
    /**
     * The scheduler to share with the test's own `runTest`, for code that hops between dispatchers mid-flow (a `flowOn`, a
     * `combine`): a second scheduler there fails with "Detected use of different schedulers".
     */
    scheduler: TestCoroutineScheduler? = null,
) : AppDispatchers {
    private val delegate: TestDispatcher =
        if (eager) UnconfinedTestDispatcher(scheduler) else StandardTestDispatcher(scheduler)

    override val main: CoroutineDispatcher = delegate
    override val io: CoroutineDispatcher = delegate
    override val default: CoroutineDispatcher = delegate

    /**
     * Real parallelism is never wanted in a unit test: a `limited` dispatcher that actually ran
     * concurrently would make an assertion about ordering flaky. The name and the parallelism are
     * accepted and ignored, which keeps the test deterministic.
     */
    override fun limited(name: String, parallelism: Int): CoroutineDispatcher = delegate
}
