// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationInfo
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The Sending list's state: every send, newest first, and the destinations and profiles that can name them. */
data class SendingUiState(
    val jobs: List<UploadJob> = emptyList(),
    /** The destinations this build offers and the policy allows, so each row can say where its file is going. */
    val destinations: List<DestinationInfo> = emptyList(),
    /** The name of each profile, by its destination id (`profile:<id>`), so a row sent through one names the profile. */
    val profileNames: Map<String, String> = emptyMap(),
    /** True once the queue has been read at least once, so an empty list is not shown while it loads. */
    val loaded: Boolean = false,
    /** The outcome of the last Try again the queue refused, as the send's own message key, or null (A10a-004). */
    val messageKey: String? = null,
    /** The settings that hold a cloud send back, so a waiting row says which wait it is in (see [SendWork.waitReason]). */
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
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
    private val settings: TypedSettingsStore<SendToSettings>,
) : ViewModel() {
    /** The outcome of the last retry the queue refused, as a message key (see [SendingUiState.messageKey]). */
    private val notice = MutableStateFlow<String?>(null)

    val state: StateFlow<SendingUiState> = combine(queue.observeAll(), profiles.observe(), notice, settings.flow) {
            jobs, saved, outcome, current ->
        SendingUiState(
            jobs = jobs,
            destinations = uploads.filter { it.isOffered() && policy.allows(it.id) }.sortedBy { it.order },
            profileNames = saved.associate { DestinationIds.profile(it.id) to it.name },
            loaded = true,
            messageKey = outcome,
            wifiOnly = current.wifiOnly,
            chargingOnly = current.chargingOnly,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SendingUiState())

    /**
     * Starts a failed, cancelled or waiting send again. When the queue refuses (the document or its destination is gone), the list says so:
     * a tap that did nothing would look broken (A10a-004). A send that reached its folder but could not be moved there is moved again, and
     * the row says so when that fails too.
     */
    fun retry(jobId: Long) {
        viewModelScope.launchSafely("SendingViewModel.retry") {
            val job = sendQueue.jobFor(jobId)
            if (job?.state == UploadJobState.SENT && job.reasonKey == SendQueue.REASON_MOVE_FAILED) {
                notice.value = if (sendQueue.retryMove(jobId)) null else SendTargetsViewModel.MESSAGE_MOVE_FAILED
                return@launchSafely
            }
            notice.value = when (sendQueue.retry(jobId)) {
                SendRequest.NoDocument -> SendTargetsViewModel.MESSAGE_NO_DOCUMENT
                // A send to the folder that has no folder chosen (F2) is said as that, so the list says what to choose.
                SendRequest.NoDestination -> if (folderMissingFor(jobId)) {
                    SendTargetsViewModel.MESSAGE_NO_FOLDER
                } else {
                    SendTargetsViewModel.MESSAGE_NO_DESTINATION
                }
                is SendRequest.Queued, is SendRequest.AlreadySent -> null
            }
        }
    }

    /** Stops a send that has not finished. */
    fun cancel(jobId: Long) {
        viewModelScope.launchSafely("SendingViewModel.cancel") { sendQueue.cancel(jobId) }
    }

    /** True when the send [jobId] goes to the folder and no folder is chosen, so the queue refused it for that reason. */
    private suspend fun folderMissingFor(jobId: Long): Boolean {
        val destination = sendQueue.jobFor(jobId)?.destinationId ?: return false
        return sendQueue.needsFolder(destination)
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
