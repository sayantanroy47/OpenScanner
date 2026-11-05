// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.Folder
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.ProfileEditorRoute
import app.openscanner.core.navigation.OneNoteSectionRoute
import app.openscanner.core.navigation.SharePointLibraryRoute
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.SendingRoute
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressConsentWriter
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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
    /** The library's folders, for "Move to a folder after sending". */
    val libraryFolders: List<Folder> = emptyList(),
    /** The upload destinations this build offers and the policy allows, in their order: where a profile can send. */
    val destinations: List<UploadDestination> = emptyList(),
    /** True when a connection could not begin because the consent it needs could not be saved (X7-010). */
    val consentNotSaved: Boolean = false,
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
    /** The library's folders, which "Move to a folder after sending" chooses from. */
    private val folders: FolderRepository,
    /** Writes the consent; false when the write was refused, and the connection does not begin (X7-010). */
    private val consentWriter: EgressConsentWriter,
) : ViewModel() {
    private val local = MutableStateFlow(DestinationsSettingsState())
    private val _state = MutableStateFlow(DestinationsSettingsState())
    val state: StateFlow<DestinationsSettingsState> = _state.asStateFlow()

    /**
     * The destinations whose sign-in the person began here and that have not finished yet. A sign-in that is abandoned, refused, or lost
     * on the way back leaves its row saying so, rather than "Not connected" with no reason.
     */
    private val begun = mutableSetOf<String>()

    init {
        viewModelScope.launchSafely("DestinationsSettingsViewModel.init") {
            combine(
                settings.flow,
                queue.observeAll(),
                local,
                profiles.observe(),
                folders.observeAll(),
            ) { stored, jobs, extra, saved, all ->
                val allowed = uploads.filter { it.isOffered() && policy.allows(it.id) }.sortedBy { it.order }
                DestinationsSettingsState(
                    settings = stored,
                    connections = extra.connections,
                    connectProblems = extra.connectProblems,
                    accounts = allowed.filter { it.id != DestinationIds.FOLDER },
                    pending = jobs.count { it.isPending() },
                    profiles = saved,
                    destinations = allowed,
                    libraryFolders = all,
                )
            }.collect { _state.value = it }
        }
        refreshConnections()
    }

    fun setAutoExport(on: Boolean) = update { it.copy(autoExport = on) }

    fun setInboxMode(on: Boolean) = update { it.copy(inboxMode = on) }

    /** The library folder sent documents move to; null for the default, "Sent". */
    fun setInboxFolder(folderId: String?) = update { it.copy(inboxFolderId = folderId) }

    fun setSendFormat(format: ExportFormat) = update { it.copy(sendFormat = format.id) }

    fun setWifiOnly(on: Boolean) = update { it.copy(wifiOnly = on) }

    fun setChargingOnly(on: Boolean) = update { it.copy(chargingOnly = on) }

    /** The folder the person chose, as a tree URI; null forgets it. The screen has already taken the persisted grant. */
    fun setFolder(uri: String?) = update { it.copy(defaultFolderUri = uri, autoExport = it.autoExport && uri != null) }

    fun setEmailRecipient(value: String) = update { it.copy(emailRecipient = value) }

    fun setEmailSelfAddress(value: String) = update { it.copy(emailSelfAddress = value) }

    fun setEmailSubject(value: String) = update { it.copy(emailSubject = value) }

    fun setEmailBody(value: String) = update { it.copy(emailBody = value) }

    /** Appends a template token to the stored subject. It appends inside the update, so two taps in a row both land. */
    fun appendEmailSubject(token: String) = update { it.copy(emailSubject = it.emailSubject + token) }

    fun appendEmailBody(token: String) = update { it.copy(emailBody = it.emailBody + token) }

    /**
     * Begins connecting [destinationId]: the destination's sign-in intent, or null when it has none. Turns the destinations consent on
     * when it was off, so the request the sign-in leads to is allowed.
     */
    suspend fun connect(context: Context, destinationId: String): Intent? {
        val destination = uploads.firstOrNull { it.id == destinationId } ?: return null
        local.value = local.value.copy(consentNotSaved = false)
        val current = privacy.get().consent
        if (current == EgressConsent.None.name || current == EgressConsent.DownloadsOnly.name) {
            // A refused write means the upload would be refused too, so the sign-in does not begin.
            if (!consentWriter.write(EgressConsent.Destinations)) {
                local.value = local.value.copy(consentNotSaved = true)
                return null
            }
        }
        // The sign-in intent is built from the key store, a disk read the first time, so it is not built on the main thread.
        val intent = withContext(Dispatchers.IO) { destination.connectIntent(context) }
        if (intent != null) begun += destinationId
        return intent
    }

    /** Completes any connection the browser began, then reads every connection again. Called when the screen is resumed. */
    fun onResume() {
        viewModelScope.launchSafely("DestinationsSettingsViewModel.onResume") {
            // Off the main thread: a destination reads its sign-in from the key store, which is a disk read.
            val finished = withContext(Dispatchers.IO) {
                uploads.filter { it.isOffered() && it.finishConnect() }.map { it.id }
            }
            begun.removeAll(finished.toSet())
            refreshConnections()
        }
    }

    /** Forgets [destinationId]'s sign-in. Nothing is sent to it until the person connects again. */
    fun disconnect(destinationId: String) {
        viewModelScope.launchSafely("DestinationsSettingsViewModel.disconnect") {
            // Clearing the sign-in reads and deletes the key store's entries, so it runs off the main thread.
            withContext(Dispatchers.IO) { uploads.firstOrNull { it.id == destinationId }?.disconnect() }
            refreshConnections()
        }
    }

    fun openSending() {
        navigator.goTo(SendingRoute)
    }

    /** The picker a connected destination offers to choose what it sends to, or null when it has nothing to choose (M7 7.1, 7.4). */
    fun chooseRoute(destinationId: String): NavKey? = when (destinationId) {
        DestinationIds.SHAREPOINT -> SharePointLibraryRoute
        DestinationIds.ONENOTE -> OneNoteSectionRoute
        else -> null
    }

    fun openChoose(destinationId: String) {
        chooseRoute(destinationId)?.let(navigator::goTo)
    }

    /** Opens the editor for a new profile, or for the profile [profileId]. */
    fun openProfile(profileId: Long?) {
        navigator.goTo(ProfileEditorRoute(profileId = profileId))
    }

    private fun refreshConnections() {
        viewModelScope.launchSafely("DestinationsSettingsViewModel.refreshConnections") {
            val shown = uploads.filter { it.isOffered() && policy.allows(it.id) }
            val (found, problems) = withContext(Dispatchers.IO) {
                shown.associate { it.id to it.connection() } to
                    shown.mapNotNull { destination -> destination.connectProblem()?.let { destination.id to it } }.toMap()
            }
            // A destination's own reason wins. Otherwise a sign-in begun here and still unfinished is said to be unfinished.
            val unfinished = begun
                .filter { id -> found[id] !is DestinationConnection.Connected && id !in problems }
                .associateWith { R.string.os_feature_sendto_impl_connect_not_finished }
            local.value = local.value.copy(connections = found, connectProblems = problems + unfinished)
        }
    }

    private fun update(change: (SendToSettings) -> SendToSettings) {
        viewModelScope.launchSafely("DestinationsSettingsViewModel.update") {
            // A full disk or a settings file that will not write must not end the app on a switch. The change is lost, and the next
            // read shows what was actually stored.
            try {
                settings.update(change)
            } catch (failed: IOException) {
                OsLog.w("Destinations", "a setting could not be saved: ${failed::class.simpleName}")
            }
        }
    }

    private fun UploadJob.isPending(): Boolean = state == UploadJobState.QUEUED ||
        state == UploadJobState.RUNNING || state == UploadJobState.WAITING || state == UploadJobState.NEEDS_SIGN_IN

    companion object {
        /** The formats a send can write: single files that every destination takes (FR-SND-003). */
        val SEND_FORMATS: List<ExportFormat> = listOf(ExportFormat.PDF, ExportFormat.ZIP, ExportFormat.TXT)
    }
}
