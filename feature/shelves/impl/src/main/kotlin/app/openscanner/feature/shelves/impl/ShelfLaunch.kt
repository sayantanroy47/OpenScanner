// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Runs a shelf's write in the view model's scope so that a repository that throws ends in [onFailed] and not in a crash of the app
 * (A9c-X03). A cancellation still goes up, so a screen that leaves stops its work.
 */
internal fun ViewModel.guardedLaunch(
    onFailed: () -> Unit = {},
    block: suspend () -> Unit,
): Job = viewModelScope.launch {
    try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        onFailed()
    }
}
