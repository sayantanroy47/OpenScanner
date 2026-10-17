// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationInfo
import app.openscanner.feature.sendto.api.IntentDestination
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** A destination as the share sheet lists it, in the order its contribution gives. */
sealed interface SendTarget {
    val info: DestinationInfo

    /** A destination the queue sends to in the background. */
    data class Upload(override val info: UploadDestination) : SendTarget

    /** A destination that takes the file into another app, in the foreground. */
    data class Hand(override val info: IntentDestination) : SendTarget
}

/** What the share sheet's destination row shows. */
data class SendTargetsState(
    val targets: List<SendTarget> = emptyList(),
    /** The last send's outcome, as a reason key the screen turns into words, or null. */
    val messageKey: String? = null,
    /** True once the person has been asked for permission to show send notifications (FR-SND-007). */
    val notificationsAsked: Boolean = false,
)

/**
 * The destinations the share sheet offers, and the one-tap send to an upload destination (FR-SND-003, FR-SND-005, FR-SND-006).
 *
 * The list is every destination the build offers, in its order, with the "email to myself" preset only once the person has set
 * their own address: a button that addresses nobody would be a dead end. An intent destination is not started here. It needs the
 * exported file's URIs, which the share screen has; it asks this model for nothing more than the list.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class SendTargetsViewModel(
    private val uploads: Set<UploadDestination>,
    private val intents: Set<IntentDestination>,
    private val queue: SendQueue,
    private val settings: TypedSettingsStore<SendToSettings>,
) : ViewModel() {
    private val message = MutableStateFlow<String?>(null)
    private val _state = MutableStateFlow(SendTargetsState())
    val state: StateFlow<SendTargetsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(settings.flow, message) { current, outcome ->
                SendTargetsState(
                    targets = targetsFor(current),
                    messageKey = outcome,
                    notificationsAsked = current.notificationsAsked,
                )
            }.collect { _state.value = it }
        }
    }

    /** The targets this build offers for [settings]. Public so a test states the rule without a coroutine. */
    fun targetsFor(current: SendToSettings): List<SendTarget> {
        val offeredUploads = uploads.filter { it.isOffered() }.map { SendTarget.Upload(it) }
        val offeredHand = intents
            .filter { it.isOffered() }
            .filter { it.id != DestinationIds.EMAIL_SELF || current.emailSelfAddress.isNotBlank() }
            .map { SendTarget.Hand(it) }
        return (offeredUploads + offeredHand).sortedBy { it.info.order }
    }

    /**
     * Queues [documentId] for [destinationId], an upload destination. The message says what happened: started, already there, or
     * not available. Nothing is exported on the calling thread.
     */
    fun send(documentId: DocumentId, destinationId: String) {
        viewModelScope.launch {
            message.value = when (queue.request(documentId, destinationId)) {
                is SendRequest.Queued -> MESSAGE_QUEUED
                is SendRequest.AlreadySent -> MESSAGE_ALREADY_SENT
                SendRequest.NoDestination -> MESSAGE_NO_DESTINATION
                SendRequest.NoDocument -> MESSAGE_NO_DOCUMENT
            }
        }
    }

    fun dismissMessage() {
        message.value = null
    }

    /** Records that the notification permission has been asked for, so the question is not asked again. */
    fun markNotificationsAsked() {
        viewModelScope.launch { settings.update { it.copy(notificationsAsked = true) } }
    }

    companion object {
        const val MESSAGE_QUEUED = "send_queued"
        const val MESSAGE_ALREADY_SENT = "send_already_sent"
        const val MESSAGE_NO_DESTINATION = "send_no_destination"
        const val MESSAGE_NO_DOCUMENT = "send_no_document"
    }
}
