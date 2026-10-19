// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.ProfileEditorRoute
import app.openscanner.core.navigation.OneNoteSectionRoute
import app.openscanner.core.navigation.SharePointLibraryRoute
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.SendingRoute
import app.openscanner.core.security.EgressConsent
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Destinations settings show. */
data class DestinationsSettingsState(
    val settings: SendToSettings = SendToSettings.Default,
    /** Each cloud destination's connection, by id, as the destination last reported it. */
    val connections: Map<String, DestinationConnection> = emptyMap(),
    /** Why a destination's last connection attempt was refused, by id, as a string resource. */
    val connectProblems: Map<String, Int> = emptyMap(),
    /** The destinations this build offers that need an account, in their order. */
    val accounts: List<UploadDestination> = emptyList(),
    /** The number of sends still waiting, running or needing a sign-in: the Sending row's count. */
    val pending: Int = 0,
    /** The single-file formats a send can write. */
    val formats: List<ExportFormat> = DestinationsSettingsViewModel.SEND_FORMATS,
    /** The destination profiles, in their order (FR-SND-008). Each names a destination in [destinations]. */
    val profiles: List<DestinationProfile> = emptyList(),
    /** The upload destinations this build offers and the policy allows, in their order: where a profile can send. */
    val destinations: List<UploadDestination> = emptyList(),
)

/**
 * The Destinations settings' state and changes (FR-SND-003, 005, 006, 007).
 *
 * Every change is written to [SendToSettings] at once; there is no save button, which is how the rest of Settings works. A cloud
 * connection is begun here, by starting the destination's own sign-in screen, and completed when the app is back in front of the
 * person ([onResume]). Beginning a connection also turns on the network consent for destinations, because the person has just asked
 * for one: the choice is visible on the Privacy screen, and it can be turned off there.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class DestinationsSettingsViewModel(
    private val settings: TypedSettingsStore<SendToSettings>,
    private val privacy: TypedSettingsStore<PrivacySettings>,
    private val uploads: Set<UploadDestination>,
    private val queue: UploadQueueRepository,
    private val navigator: AppNavigator,
    private val policy: DestinationPolicy,
    private val profiles: ProfileStore,
    @Named("egressConsentSink") private val setConsent: (EgressConsent) -> Unit,
) : ViewModel() {
    private val local = MutableStateFlow(DestinationsSettingsState())
    private val _state = MutableStateFlow(DestinationsSettingsState())
    val state: StateFlow<DestinationsSettingsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(settings.flow, queue.observeAll(), local, profiles.observe()) { stored, jobs, extra, saved ->
                val allowed = uploads.filter { it.isOffered() && policy.allows(it.id) }.sortedBy { it.order }
                DestinationsSettingsState(
                    settings = stored,
                    connections = extra.connections,
                    connectProblems = extra.connectProblems,
                    accounts = allowed.filter { it.id != DestinationIds.FOLDER },
                    pending = jobs.count { it.isPending() },
                    profiles = saved,
                    destinations = allowed,
                )
            }.collect { _state.value = it }
        }
        refreshConnections()
    }

    fun setAutoExport(on: Boolean) = update { it.copy(autoExport = on) }

    fun setInboxMode(on: Boolean) = update { it.copy(inboxMode = on) }

    fun setSendFormat(format: ExportFormat) = update { it.copy(sendFormat = format.id) }

    fun setWifiOnly(on: Boolean) = update { it.copy(wifiOnly = on) }

    fun setChargingOnly(on: Boolean) = update { it.copy(chargingOnly = on) }

    /** The folder the person chose, as a tree URI; null forgets it. The screen has already taken the persisted grant. */
    fun setFolder(uri: String?) = update { it.copy(defaultFolderUri = uri, autoExport = it.autoExport && uri != null) }

    fun setEmailRecipient(value: String) = update { it.copy(emailRecipient = value) }

    fun setEmailSelfAddress(value: String) = update { it.copy(emailSelfAddress = value) }

    fun setEmailSubject(value: String) = update { it.copy(emailSubject = value) }

    fun setEmailBody(value: String) = update { it.copy(emailBody = value) }

    /**
     * Begins connecting [destinationId]: the destination's sign-in intent, or null when it has none. Turns the destinations consent on
     * when it was off, so the request the sign-in leads to is allowed.
     */
    suspend fun connect(context: Context, destinationId: String): Intent? {
        val destination = uploads.firstOrNull { it.id == destinationId } ?: return null
        val current = privacy.get().consent
        if (current == EgressConsent.None.name || current == EgressConsent.DownloadsOnly.name) {
            setConsent(EgressConsent.Destinations)
        }
        return destination.connectIntent(context)
    }

    /** Completes any connection the browser began, then reads every connection again. Called when the screen is resumed. */
    fun onResume() {
        viewModelScope.launch {
            // Off the main thread: a destination reads its sign-in from the key store, which is a disk read.
            withContext(Dispatchers.IO) {
                uploads.forEach { destination ->
                    if (destination.isOffered()) destination.finishConnect()
                }
            }
            refreshConnections()
        }
    }

    /** Forgets [destinationId]'s sign-in. Nothing is sent to it until the person connects again. */
    fun disconnect(destinationId: String) {
        viewModelScope.launch {
            uploads.firstOrNull { it.id == destinationId }?.disconnect()
            refreshConnections()
        }
    }

    fun openSending() {
        navigator.goTo(SendingRoute)
    }

    /** Opens the editor for a new profile, or for the profile [profileId]. */
    /** The picker a connected destination offers to choose what it sends to, or null when it has nothing to choose (M7 7.1, 7.4). */
    fun chooseRoute(destinationId: String): NavKey? = when (destinationId) {
        DestinationIds.SHAREPOINT -> SharePointLibraryRoute
        DestinationIds.ONENOTE -> OneNoteSectionRoute
        else -> null
    }

    fun openChoose(destinationId: String) {
        chooseRoute(destinationId)?.let(navigator::goTo)
    }

    fun openProfile(profileId: Long?) {
        navigator.goTo(ProfileEditorRoute(profileId = profileId))
    }

    private fun refreshConnections() {
        viewModelScope.launch {
            val shown = uploads.filter { it.isOffered() && policy.allows(it.id) }
            val (found, problems) = withContext(Dispatchers.IO) {
                shown.associate { it.id to it.connection() } to
                    shown.mapNotNull { destination -> destination.connectProblem()?.let { destination.id to it } }.toMap()
            }
            local.value = local.value.copy(connections = found, connectProblems = problems)
        }
    }

    private fun update(change: (SendToSettings) -> SendToSettings) {
        viewModelScope.launch { settings.update(change) }
    }

    private fun UploadJob.isPending(): Boolean = state == UploadJobState.QUEUED ||
        state == UploadJobState.RUNNING || state == UploadJobState.WAITING || state == UploadJobState.NEEDS_SIGN_IN

    companion object {
        /** The formats a send can write: single files that every destination takes (FR-SND-003). */
        val SEND_FORMATS: List<ExportFormat> = listOf(ExportFormat.PDF, ExportFormat.ZIP, ExportFormat.TXT)
    }
}
