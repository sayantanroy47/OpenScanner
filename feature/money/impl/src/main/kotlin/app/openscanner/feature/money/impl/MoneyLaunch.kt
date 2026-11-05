// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Starts [work] on the view model's scope. A failure that is not a cancellation is logged and handed to [onFailure], which shows the
 * screen its error; it is never raised, because an exception that leaves a `viewModelScope` coroutine ends the app (A12d-005). A
 * cancellation is passed on, so a read that was replaced by a newer one stops quietly.
 */
internal fun ViewModel.launchGuarded(tag: String, onFailure: () -> Unit, work: suspend () -> Unit): Job = viewModelScope.launch {
    try {
        work()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        OsLog.e("Money", tag, failure)
        onFailure()
    }
}
