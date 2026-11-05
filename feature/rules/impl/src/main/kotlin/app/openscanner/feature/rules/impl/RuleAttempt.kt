// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import kotlinx.coroutines.CancellationException

/**
 * Runs one store, engine or library call that a screen started, and returns its outcome as a [Result]. A cancelled coroutine is
 * rethrown, because it means the screen has gone rather than that the call failed; any other exception becomes a failure the
 * screen can say something about, so it never ends the app.
 */
internal suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}
