// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import kotlinx.coroutines.CancellationException

/**
 * Runs a repository write and reports a failure as [errorKey] (R14b).
 *
 * A cancelled write is not a failed one: `runCatching` would turn the [CancellationException] into a failure, and the caller would then
 * report an error for a change that may have landed, or carry on after its scope was cancelled. This rethrows the cancellation instead.
 */
internal inline fun <T> writeResult(errorKey: String, block: () -> T): OsResult<T> = try {
    OsResult.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (failure: Exception) {
    OsResult.failure(OsError.Failed(errorKey, failure))
}
