// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Makes `viewModelScope` (which runs on the main dispatcher) run in a host test, without a scheduler of its own.
 *
 * The main dispatcher is unconfined on the real clock, not a test dispatcher: the lock's wrong-PIN countdown is a `delay`, and a
 * test dispatcher only runs a `delay` when a test advances its scheduler, which these tests never do. The tests wait with
 * [eventually] on real time instead.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}
