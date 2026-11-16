// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationInfo
import app.openscanner.feature.sendto.api.DestinationPolicy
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

/** A destination as the share sheet lists it, in the order its contribution gives. */
sealed interface SendTarget {
    val info: DestinationInfo

    /** A destination the queue sends to in the background. */
    data class Upload(override val info: UploadDestination) : SendTarget

    /** A destination that takes the file into another app, in the foreground. */
    data class Hand(override val info: IntentDestination) : SendTarget
}

/**
 * A send a saved place started from the share sheet (Milestone R, R.fix1): the job the sheet's Undo cancels while no worker has started
 * it, and whether the send is held for Wi-Fi or charging (the snackbar then says it waits in Sending).
 */
data class QueuedSend(val jobId: Long, val waits: Boolean)

/** A destination profile as the share sheet's chips show it (FR-SND-008): one tap sends through it. */
data class ProfileChip(
    /** The id a send is queued under, `profile:<id>`. */
    val destinationId: String,
    /** The name the person gave the profile. */
    val name: String,
)

/** What the share sheet's destination row shows. */
data class SendTargetsState(
    val targets: List<SendTarget> = emptyList(),
    /**
     * The ids of the queued places whose sends are held for Wi-Fi or charging. A place not in it never waits (a folder on the phone, or
     * a cloud place with no such setting on), so its row does not say it waits.
     */
    val holdingIds: Set<String> = emptySet(),
    /** The profiles the person can send through, in their order. Empty hides the chips. */
    val profiles: List<ProfileChip> = emptyList(),
    /** The last send's outcome, as a reason key the screen turns into words, or null. */
    val messageKey: String? = null,
    /** True once the person has been asked for permission to show send notifications (FR-SND-007). */
    val notificationsAsked: Boolean = false,
    /** What each place sends by default, by its id (a destination id, or `profile:<id>`), for the share sheet's adjust step (R.9). */
    val placeDefaults: Map<String, PlaceDefault> = emptyMap(),
)

/**
 * The destinations the share sheet offers, and the one-tap send to an upload destination or a profile (FR-SND-003, FR-SND-005,
 * FR-SND-006, FR-SND-008).
 *
 * The list is every destination the build offers and the [DestinationPolicy] allows, in its order, with the "email to myself" preset
 * only once the person has set their own address: a button that addresses nobody would be a dead end. A destination the policy refuses
 * is treated exactly as one that is not offered. An intent destination is not started here. It needs the exported file's URIs, which
 * the share screen has; it asks this model for nothing more than the list.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class SendTargetsViewModel(
    private val uploads: Set<UploadDestination>,
    private val intents: Set<IntentDestination>,
    private val queue: SendQueue,
    private val settings: TypedSettingsStore<SendToSettings>,
    private val policy: DestinationPolicy,
    private val profiles: ProfileStore,
) : ViewModel() {
    private val message = MutableStateFlow<String?>(null)
    private val _state = MutableStateFlow(SendTargetsState())
    val state: StateFlow<SendTargetsState> = _state.asStateFlow()

    init {
        viewModelScope.launchSafely("SendTargets.init") {
            combine(settings.flow, message, profiles.observe()) { current, outcome, all ->
                SendTargetsState(
                    targets = targetsFor(current),
                    holdingIds = holdingIdsFor(current, all),
                    profiles = all.usableWith(uploads, policy).map { ProfileChip(DestinationIds.profile(it.id), it.name) },
                    messageKey = outcome,
                    notificationsAsked = current.notificationsAsked,
                    placeDefaults = placeDefaultsFor(current, all),
                )
            }.collect { _state.value = it }
        }
    }

    /** The targets this build offers for [current]. Public so a test states the rule without a coroutine. */
    fun targetsFor(current: SendToSettings): List<SendTarget> {
        val offeredUploads = uploads
            .filter { it.isOffered() && policy.allows(it.id) }
            .map { SendTarget.Upload(it) }
        val offeredHand = intents
            .filter { it.isOffered() && policy.allows(it.id) }
            .filter { it.id != DestinationIds.EMAIL_SELF || current.emailSelfAddress.isNotBlank() }
            .map { SendTarget.Hand(it) }
        return (offeredUploads + offeredHand).sortedBy { it.info.order }
    }

    /**
     * Queues [documentId] for [destinationId], an upload destination or a profile (`profile:<id>`). The message says what happened: started,
     * already there, or not available. Nothing is exported on the calling thread.
     *
     * [choice], when the share sheet's adjust step made one, is what the place keeps from now on (R.9): it is saved before the send is
     * asked for, so the send is built with it.
     *
     * [onQueued] runs once when this call started a new send (R.fix1), so the sheet can offer Undo for it; it does not run for a send
     * that was already queued or sent.
     */
    fun send(
        documentId: DocumentId,
        destinationId: String,
        choice: PlaceDefault? = null,
        onQueued: (QueuedSend) -> Unit = {},
    ) {
        viewModelScope.launchSafely("SendTargets.send") {
            if (choice != null) saveDefault(destinationId, choice)
            // A folder send with no folder chosen is said as that, with what to do, not as a missing destination (F2).
            if (queue.needsFolder(destinationId)) {
                message.value = MESSAGE_NO_FOLDER
                return@launchSafely
            }
            message.value = when (val request = queue.request(documentId, destinationId, askedByPerson = true)) {
                is SendRequest.Queued -> {
                    if (request.started) {
                        onQueued(QueuedSend(jobId = request.job.id, waits = waitsInSending(destinationId)))
                    }
                    MESSAGE_QUEUED
                }

                is SendRequest.AlreadySent -> {
                    MESSAGE_ALREADY_SENT
                }

                SendRequest.NoDestination -> {
                    MESSAGE_NO_DESTINATION
                }

                SendRequest.NoDocument -> {
                    MESSAGE_NO_DOCUMENT
                }
            }
        }
    }

    /**
     * Undoes a send that [send] reported through `onQueued` (R.fix1): true when it was cancelled, false when a worker had already started
     * it, so it will finish.
     */
    suspend fun undoQueued(jobId: Long): Boolean = queue.undoQueued(jobId)

    /** True when the send to [destinationId] is held for Wi-Fi or charging, so the sheet's snackbar says it waits in Sending. */
    private suspend fun waitsInSending(destinationId: String): Boolean =
        UploadConstraints.waits(profiles.destinationOf(destinationId), settings.get())

    /**
     * Keeps [choice] as what the place [placeId] sends: a profile's own format and preset, or the send settings' entry for a destination
     * that is not a profile. A place that is already set to it is not written again.
     */
    private suspend fun saveDefault(placeId: String, choice: PlaceDefault) {
        val profileId = DestinationIds.profileIdOf(placeId)
        if (profileId != null) {
            val profile = profiles.get(profileId) ?: return
            if (profile.format == choice.format.id && profile.compressionPresetId == choice.presetId) return
            // A password is only used by a PDF, but a place that becomes another format keeps its saved one (A10b-101), as the profile
            // editor does: switching back to PDF then protects the files again instead of sending them open without a word.
            profiles.save(profile.copy(format = choice.format.id, compressionPresetId = choice.presetId), PasswordChange.Keep)
        } else {
            settings.update {
                it.copy(
                    placeFormats = it.placeFormats + (placeId to choice.format.id),
                    placePresets = SharePlaces.storedPresetFor(placeId, choice.presetId)
                        ?.let { preset -> it.placePresets + (placeId to preset) } ?: (it.placePresets - placeId),
                )
            }
        }
    }

    /** The places whose sends are held for Wi-Fi or charging under [current]; a folder is never held (see [UploadConstraints.waits]). */
    private fun holdingIdsFor(current: SendToSettings, all: List<DestinationProfile>): Set<String> =
        uploads.filter { UploadConstraints.waits(it.id, current) }.map { it.id }.toSet() +
            all.filter { UploadConstraints.waits(it.destinationId, current) }.map { DestinationIds.profile(it.id) }

    /** The default of every place this build offers: each usable destination, and each usable profile under its `profile:<id>` id. */
    private fun placeDefaultsFor(current: SendToSettings, all: List<DestinationProfile>): Map<String, PlaceDefault> {
        val destinations = uploads
            .filter { it.isOffered() && policy.allows(it.id) }
            .associate { it.id to SharePlaces.ofDestination(current, it.id) }
        val profilesOffered = all.usableWith(uploads, policy)
            .associate { DestinationIds.profile(it.id) to SharePlaces.ofProfile(it) }
        return destinations + profilesOffered
    }

    fun dismissMessage() {
        message.value = null
    }

    /** Records that the notification permission has been asked for, so the question is not asked again. */
    fun markNotificationsAsked() {
        viewModelScope.launchSafely("SendTargets.markNotificationsAsked") { settings.update { it.copy(notificationsAsked = true) } }
    }

    companion object {
        const val MESSAGE_QUEUED = "send_queued"
        const val MESSAGE_ALREADY_SENT = "send_already_sent"
        const val MESSAGE_NO_DESTINATION = "send_no_destination"
        const val MESSAGE_NO_DOCUMENT = "send_no_document"

        /** A send to the folder when no folder is chosen: the sheet says where to choose one. */
        const val MESSAGE_NO_FOLDER = "send_no_folder"

        /** A move to a folder after sending that was tried again and failed again (the Sending list says so). */
        const val MESSAGE_MOVE_FAILED = "send_move_failed"
    }
}
