// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Every dispatcher unconfined, for this module's tests. `core:testing`'s `TestDispatchers` cannot be used here: that module
 * depends on this one, and a test dependency on it would turn the module graph around.
 */
internal class UnconfinedDispatchers : AppDispatchers {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined

    override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
}
