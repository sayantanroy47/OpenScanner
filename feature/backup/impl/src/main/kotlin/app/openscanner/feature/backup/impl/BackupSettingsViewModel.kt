// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.annotation.SuppressLint
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.launchSafely
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** An upload destination scheduled backups can go to. */
data class BackupTarget(val id: String, val label: String)

/** What Settings → Backup shows. */
data class BackupSettingsState(
    val settings: BackupSettings = BackupSettings.Default,
    /** Whether the scheduled backups' passphrase is set. */
    val passphraseSet: Boolean = false,
    /** The upload destinations this build offers and the policy allows, other than the folder, in their order. */
    val targets: List<BackupTarget> = emptyList(),
    /** What the last restore on this install came to, and when; null when there has been none in the last two weeks. */
    val lastRestore: Pair<RestoreOutcome, Long>? = null,
)

/**
 * Settings → Backup's state and changes (FR-SND-013).
 *
 * Every change is written at once and the periodic work follows it. Turning scheduling on needs a passphrase first (the screen
 * asks for one); turning it off forgets the passphrase, so a secret that nothing uses is not kept.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
// Its Context is the Application (AppGraph.applicationContext), which outlives every view model: nothing leaks.
@SuppressLint("StaticFieldLeak")
class BackupSettingsViewModel(
    private val context: Context,
    private val store: BackupStore,
    private val scheduler: BackupScheduler,
    private val destinations: Set<UploadDestination>,
    private val policy: DestinationPolicy,
    private val dispatchers: AppDispatchers,
) : ViewModel() {
    /**
     * Whether the passphrase is set. Read off the main thread: the read opens the Keystore and decrypts, which can take a
     * noticeable time. The read can only raise it, so a passphrase set meanwhile is not taken back.
     */
    private val passphraseSet = MutableStateFlow(false)
    private val _state = MutableStateFlow(BackupSettingsState())
    val state: StateFlow<BackupSettingsState> = _state.asStateFlow()

    init {
        val targets = destinations
            .filter { it.id != DestinationIds.FOLDER && it.isOffered() && policy.allows(it.id) }
            .sortedBy { it.order }
            .map { BackupTarget(it.id, it.label(context)) }
        // A restore is mentioned for two weeks: long enough to be read after the restart, not forever.
        val lastRestore = PendingRestore.lastOutcome(context)
            ?.takeIf { (_, at) -> System.currentTimeMillis() - at < NOTICE_MILLIS }
        viewModelScope.launchSafely("BackupSettingsViewModel.init") {
            val found = withContext(dispatchers.io) { store.passphrase() != null }
            passphraseSet.update { it || found }
        }
        viewModelScope.launchSafely("BackupSettingsViewModel.init") {
            combine(store.settings.flow, passphraseSet) { settings, hasPassphrase ->
                BackupSettingsState(settings, hasPassphrase, targets, lastRestore)
            }.collect { _state.value = it }
        }
    }

    /** Sets the schedule. Anything but off needs the passphrase set first. */
    fun setSchedule(schedule: BackupSchedule) {
        if (schedule != BackupSchedule.OFF && !passphraseSet.value) return
        viewModelScope.launchSafely("BackupSettingsViewModel.setSchedule") {
            if (schedule == BackupSchedule.OFF) {
                withContext(dispatchers.io) { store.clearPassphrase() }
                store.clearPending()
                passphraseSet.value = false
            }
            update { it.copy(schedule = schedule.name) }
        }
    }

    /**
     * Sets the passphrase and, when [then] is given, the schedule it was asked for. The write makes a Keystore key and commits
     * to disk, so it runs on the IO dispatcher.
     */
    fun setPassphrase(passphrase: String, then: BackupSchedule? = null) {
        if (PassphraseStrength.of(passphrase) == PassphraseStrength.TOO_SHORT) return
        viewModelScope.launchSafely("BackupSettingsViewModel.setPassphrase") {
            withContext(dispatchers.io) { store.setPassphrase(passphrase) }
            passphraseSet.value = true
            if (then != null) setSchedule(then)
        }
    }

    /** Scheduled backups go to [folderUri], a tree whose grant the picker persisted. */
    fun setFolder(folderUri: String) {
        viewModelScope.launchSafely("BackupSettingsViewModel.setFolder") { update { it.copy(folderUri = folderUri, destinationId = null) } }
    }

    /** Scheduled backups go to the upload destination [id]. */
    fun setDestination(id: String) {
        if (_state.value.targets.none { it.id == id }) return
        viewModelScope.launchSafely("BackupSettingsViewModel.setDestination") { update { it.copy(destinationId = id) } }
    }

    private suspend fun update(transform: (BackupSettings) -> BackupSettings) {
        store.settings.update(transform)
        scheduler.apply(store.settings.get())
    }

    private companion object {
        const val NOTICE_MILLIS = 14L * 24 * 60 * 60 * 1000
    }
}
