// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.feature.sendto.api.DestinationInfo
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Sending list's state: every send, newest first, and the destinations that can name them. */
data class SendingUiState(
    val jobs: List<UploadJob> = emptyList(),
    /** The destinations in this build, so each row can say where its file is going. */
    val destinations: List<DestinationInfo> = emptyList(),
    /** True once the queue has been read at least once, so an empty list is not shown while it loads. */
    val loaded: Boolean = false,
)

/**
 * The Sending list (FR-SND-007): what is queued, sending, waiting, needs a sign-in, sent or failed, with retry and cancel.
 *
 * It reads the queue's rows and nothing else: the list is what the worker wrote, so it shows what happened even after the process
 * was killed. Retry and cancel go through [SendQueue], which is the only place that starts or stops work.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class SendingViewModel(
    private val queue: UploadQueueRepository,
    private val sendQueue: SendQueue,
    private val uploads: Set<UploadDestination>,
) : ViewModel() {
    val state: StateFlow<SendingUiState> = queue.observeAll()
        .map { jobs ->
            SendingUiState(
                jobs = jobs,
                destinations = uploads.filter { it.isOffered() }.sortedBy { it.order },
                loaded = true,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SendingUiState())

    /** Starts a failed, cancelled or waiting send again. */
    fun retry(jobId: Long) {
        viewModelScope.launch { sendQueue.retry(jobId) }
    }

    /** Stops a send that has not finished. */
    fun cancel(jobId: Long) {
        viewModelScope.launch { sendQueue.cancel(jobId) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
