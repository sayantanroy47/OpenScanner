// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.undo.PendingDeleteKinds
import app.openscanner.core.data.undo.PendingDeletes
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.domain.ocr.BackfillStatus
import app.openscanner.core.domain.ocr.OcrBackfillScheduler
import app.openscanner.core.domain.pack.PackDownloadScheduler
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressConsentWriter
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.LanguagePack
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackSideloader
import app.openscanner.core.security.PackState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Text-recognition settings state (M1 task 1.2-07, FR-OCR-001, FR-OCR-005; the language packs 1.9-07).
 *
 * Same shape as `AppearanceViewModel` and `ScanningViewModel` - a store, a `StateFlow` and an `onAction` - with the
 * addition that makes this section the **Languages** screen: it also lists the packs, says what each costs, and installs,
 * cancels, removes and sideloads them.
 *
 * ## Two different questions, kept apart
 *
 * [RecognitionSettings.languageTags] is what the *person chose*; the pack manager's registry is what this *device has*.
 * They are not the same list and conflating them is the bug this split avoids: a person can choose Japanese on a phone that
 * has never downloaded it, and the section has to say so rather than silently recognising nothing.
 *
 * ## A download is always understood before it starts
 *
 * Tapping Install on a pack shows what it is - the size, and that it comes from the internet - **when downloads have not
 * been allowed yet or the pack is larger than [LanguagePack.SMALL_PACK_BYTES]**, and starts only on a second, deliberate
 * tap. Allowing downloads is part of that second tap, so the person who has never seen the Privacy screen is told what they
 * are agreeing to at the moment they agree.
 */
sealed interface RecognitionAction {
    data class SetEnabled(val enabled: Boolean) : RecognitionAction
    data class AddLanguage(val tag: String) : RecognitionAction
    data class RemoveLanguage(val tag: String) : RecognitionAction
    data class SetReuseRelatedScripts(val reuse: Boolean) : RecognitionAction

    /** Switches reading older pages in the background on or off (M1 1.21-03). */
    data class SetBackfill(val enabled: Boolean) : RecognitionAction
    data class SetBackfillWhileCharging(val enabled: Boolean) : RecognitionAction

    /** Asks to install a pack; shows the confirmation when one is due, otherwise starts the download. */
    data class InstallPack(val packId: String) : RecognitionAction

    /** The person confirmed the pack shown in the confirmation. */
    data object ConfirmInstall : RecognitionAction
    data object CancelConfirm : RecognitionAction
    data class CancelPack(val packId: String) : RecognitionAction
    data class SetMobileData(val allowed: Boolean) : RecognitionAction
    data object DismissSideloadResult : RecognitionAction
}

/** What a sideload did, for the line under the button. */
data class SideloadReport(val installed: List<String>, val incomplete: List<String>, val unrecognised: Int)

/** What the section renders: the person's choice, and what the device can do about it. */
data class RecognitionUiState(
    /** True when the consent a download needs could not be saved, so the download did not start (X7-010). */
    val consentNotSaved: Boolean = false,
    val settings: RecognitionSettings = RecognitionSettings.Default,
    val packs: List<LanguagePackStatus> = emptyList(),
    val consent: EgressConsent = EgressConsent.None,
    /** True when a pack may be downloaded over a metered connection. */
    val mobileData: Boolean = false,
    /** The pack whose download is waiting for the person's yes. */
    val confirming: LanguagePack? = null,
    val sideload: SideloadReport? = null,
    /** The background reading of older pages: running, and how far it has got (M1 1.21-03). */
    val backfill: BackfillStatus = BackfillStatus.Idle,
) {
    /** The packs that are on the device and usable. */
    val installed: List<LanguagePackStatus> get() = packs.filter { it.state == PackState.INSTALLED }

    /** The languages shown as active: the person's choice, or the device's own when they have not chosen. */
    val activeTags: List<String> get() = settings.languageTags

    /** The pack that reads [tag], from the catalogue. */
    fun packFor(tag: String): LanguagePackStatus? = packs.firstOrNull { it.pack.reads(tag) }
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RecognitionViewModel(
    private val factory: SettingsStoreFactory,
    private val languagePacks: LanguagePackManager,
    private val downloads: PackDownloadScheduler,
    private val backfill: OcrBackfillScheduler,
    private val privacy: TypedSettingsStore<PrivacySettings>,
    /** Writes the consent; false when the write was refused, so no download starts (X7-010). */
    private val consentWriter: EgressConsentWriter,
    /** The held deletes (Milestone R D4): a removed pack goes when its undo window closes, not at the tap. */
    private val pending: PendingDeletes,
) : ViewModel() {
    private val store = factory.create(
        name = "recognition",
        serializer = RecognitionSettings.serializer(),
        default = RecognitionSettings.Default,
    )

    private val local = MutableStateFlow(RecognitionUiState())
    private val _state = MutableStateFlow(RecognitionUiState())
    val state: StateFlow<RecognitionUiState> = _state.asStateFlow()

    init {
        viewModelScope.launchSafely("RecognitionViewModel.observe") {
            combine(
                store.flow,
                combine(languagePacks.registry, pending.pendingIds(PendingDeleteKinds.LANGUAGE_PACK)) { registry, held ->
                    registry to held
                },
                privacy.flow,
                local,
                backfill.status(),
            ) { settings, (registry, held), stored, extra, reading ->
                extra.copy(
                    settings = settings,
                    // A pack whose removal is held reads as not installed: it is gone as far as the person is concerned.
                    packs = registry.statuses().map { status ->
                        if (status.pack.id in held) status.copy(state = PackState.AVAILABLE) else status
                    },
                    consent = EgressConsent.entries.firstOrNull { it.name == stored.consent } ?: EgressConsent.None,
                    mobileData = stored.downloadOnMobileData,
                    backfill = reading,
                )
            }.collect { _state.value = it }
        }
        // The store's own first emission may be a frame away; seeding from `get()` means the section does not
        // render the defaults and then correct itself.
        // Read first and merged in with update: the state was read before the suspension and written after it, the collector
        // above could have written pack statuses in between, and assigning that stale copy would drop them.
        viewModelScope.launchSafely("RecognitionViewModel.seed") {
            val settings = store.get()
            _state.update { it.copy(settings = settings) }
        }
    }

    /**
     * Holds the removal of [packId] (Y1: act now, Undo for 8 seconds): the row reads as removed at once, and the pack goes when
     * the window closes ([commitRemove]) or after a restart. Persisted before the snackbar shows, so a quick Undo finds it.
     */
    suspend fun holdRemove(packId: String) = pending.schedule(packId, PendingDeleteKinds.LANGUAGE_PACK)

    /** The undo window closed: the pack goes, in the application's scope, so it goes even if this screen has. */
    fun commitRemove(packId: String) {
        pending.commitLater(packId, PendingDeleteKinds.LANGUAGE_PACK)
    }

    /** Undo: the pack stays. */
    suspend fun undoRemove(packId: String) {
        pending.cancel(packId, PendingDeleteKinds.LANGUAGE_PACK)
    }

    fun onAction(action: RecognitionAction) {
        when (action) {
            is RecognitionAction.InstallPack -> {
                request(action.packId)
            }

            RecognitionAction.ConfirmInstall -> {
                val pack = local.value.confirming ?: return
                local.value = local.value.copy(confirming = null, consentNotSaved = false)
                // A consent that already covers downloads is kept as it is. One that does not (none, or a destination alone)
                // is widened to allow them, and a connected destination stays connected, so its upload is not refused.
                val consent = _state.value.consent
                viewModelScope.launchSafely("RecognitionViewModel.consent") {
                    // The download starts only once the wider consent is kept. A refused write is said, and nothing is downloaded.
                    if (!consent.allows(EgressPurpose.LANGUAGE_PACK_DOWNLOAD) && !consentWriter.write(consent.withDownloads())) {
                        local.value = local.value.copy(consentNotSaved = true)
                        return@launchSafely
                    }
                    start(pack)
                }
            }

            RecognitionAction.CancelConfirm -> {
                local.value = local.value.copy(confirming = null)
            }

            is RecognitionAction.CancelPack -> {
                downloads.cancel(action.packId)
                languagePacks.markIdle(action.packId)
            }

            is RecognitionAction.SetMobileData -> {
                viewModelScope.launchSafely("RecognitionViewModel.mobileData") {
                    privacy.update { it.copy(downloadOnMobileData = action.allowed) }
                }
            }

            RecognitionAction.DismissSideloadResult -> {
                local.value = local.value.copy(sideload = null)
            }

            else -> {
                viewModelScope.launchSafely("RecognitionViewModel.settings") { updateSettings(action) }
            }
        }
    }

    /**
     * Installs whatever the offered files complete, with no network; reports what happened. [offer] reads the picked
     * files (a ZIP is opened, a folder walked) and runs on the IO dispatcher with the install, so a large pack does not
     * freeze the screen.
     */
    fun sideload(offer: suspend () -> List<PackSideloader.Offered>) {
        viewModelScope.launchSafely("RecognitionViewModel.sideload") {
            val outcome = withContext(Dispatchers.IO) { languagePacks.sideload(offer()) }
            local.value = local.value.copy(
                sideload = SideloadReport(outcome.installed, outcome.incomplete, outcome.unrecognised),
            )
        }
    }

    private fun request(packId: String) {
        val pack = _state.value.packs.firstOrNull { it.pack.id == packId }?.pack ?: return
        val mustAsk = !_state.value.consent.allows(EgressPurpose.LANGUAGE_PACK_DOWNLOAD) || !pack.isSmall
        if (mustAsk) local.value = local.value.copy(confirming = pack) else start(pack)
    }

    private fun start(pack: LanguagePack) {
        languagePacks.markQueued(pack.id)
        downloads.enqueue(pack.id, onMobileData = _state.value.mobileData)
    }

    private suspend fun updateSettings(action: RecognitionAction) {
        store.update { current ->
            when (action) {
                is RecognitionAction.SetEnabled -> {
                    current.copy(enabled = action.enabled)
                }

                // The bound is enforced here rather than only in the UI: a chip row that refuses the fourth tap is a UI
                // rule, and a fourth tag reaching the store from anywhere else would make the recognisers load a model
                // nothing asked for.
                is RecognitionAction.AddLanguage -> {
                    if (action.tag in current.languageTags ||
                        current.languageTags.size >= RecognitionSettings.MAX_LANGUAGES
                    ) {
                        current
                    } else {
                        current.copy(languageTags = current.languageTags + action.tag)
                    }
                }

                is RecognitionAction.RemoveLanguage -> {
                    current.copy(languageTags = current.languageTags - action.tag)
                }

                is RecognitionAction.SetBackfill -> {
                    current.copy(backfill = action.enabled)
                }

                is RecognitionAction.SetBackfillWhileCharging -> {
                    current.copy(backfillWhileCharging = action.enabled)
                }

                is RecognitionAction.SetReuseRelatedScripts -> {
                    current.copy(reuseRelatedScripts = action.reuse)
                }

                else -> {
                    current
                }
            }
        }
        // The languages or the switch changed what there is to read: ask the backfill to look, or to stop (M1 1.21-03).
        when (action) {
            // Off stops the background reading at once, and the pages it had not reached wait; on resumes it, if reading in
            // the background is on. This action does not change the other backfill settings, so the state's copies are current.
            is RecognitionAction.SetEnabled -> {
                if (action.enabled) {
                    if (state.value.settings.backfill) backfill.enqueue(state.value.settings.backfillWhileCharging)
                } else {
                    backfill.cancel()
                }
            }

            is RecognitionAction.SetBackfill -> {
                if (action.enabled) backfill.enqueue(state.value.settings.backfillWhileCharging) else backfill.cancel()
            }

            is RecognitionAction.SetBackfillWhileCharging -> {
                // The queued run carries the old rule: it is replaced by one with the new.
                backfill.cancel()
                if (state.value.settings.backfill) backfill.enqueue(action.enabled)
            }

            is RecognitionAction.AddLanguage, is RecognitionAction.RemoveLanguage -> {
                backfill.enqueue(state.value.settings.backfillWhileCharging)
            }

            else -> {
                Unit
            }
        }
    }
}
