// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationInfo
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Sending list's state: every send, newest first, and the destinations and profiles that can name them. */
data class SendingUiState(
    val jobs: List<UploadJob> = emptyList(),
    /** The destinations this build offers and the policy allows, so each row can say where its file is going. */
    val destinations: List<DestinationInfo> = emptyList(),
    /** The name of each profile, by its destination id (`profile:<id>`), so a row sent through one names the profile. */
    val profileNames: Map<String, String> = emptyMap(),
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
    private val policy: DestinationPolicy,
    private val profiles: ProfileStore,
) : ViewModel() {
    val state: StateFlow<SendingUiState> = combine(queue.observeAll(), profiles.observe()) { jobs, saved ->
        SendingUiState(
            jobs = jobs,
            destinations = uploads.filter { it.isOffered() && policy.allows(it.id) }.sortedBy { it.order },
            profileNames = saved.associate { DestinationIds.profile(it.id) to it.name },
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
