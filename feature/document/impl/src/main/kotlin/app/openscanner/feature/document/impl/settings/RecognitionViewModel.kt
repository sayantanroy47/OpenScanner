// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.domain.ocr.BackfillStatus
import app.openscanner.core.domain.ocr.OcrBackfillScheduler
import app.openscanner.core.domain.pack.PackDownloadScheduler
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.LanguagePack
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackSideloader
import app.openscanner.core.security.PackState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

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
    data class RemovePack(val packId: String) : RecognitionAction
    data class SetMobileData(val allowed: Boolean) : RecognitionAction
    data object DismissSideloadResult : RecognitionAction
}

/** What a sideload did, for the line under the button. */
data class SideloadReport(val installed: List<String>, val incomplete: List<String>, val unrecognised: Int)

/** What the section renders: the person's choice, and what the device can do about it. */
data class RecognitionUiState(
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
    @Named("egressConsentSink") private val setConsent: (EgressConsent) -> Unit,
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
        viewModelScope.launch {
            combine(
                store.flow,
                languagePacks.registry,
                privacy.flow,
                local,
                backfill.status(),
            ) { settings, registry, stored, extra, reading ->
                extra.copy(
                    settings = settings,
                    packs = registry.statuses(),
                    consent = EgressConsent.entries.firstOrNull { it.name == stored.consent } ?: EgressConsent.None,
                    mobileData = stored.downloadOnMobileData,
                    backfill = reading,
                )
            }.collect { _state.value = it }
        }
        // The store's own first emission may be a frame away; seeding from `get()` means the section does not
        // render the defaults and then correct itself.
        viewModelScope.launch { _state.value = _state.value.copy(settings = store.get()) }
    }

    fun onAction(action: RecognitionAction) {
        when (action) {
            is RecognitionAction.InstallPack -> {
                request(action.packId)
            }

            RecognitionAction.ConfirmInstall -> {
                val pack = local.value.confirming ?: return
                local.value = local.value.copy(confirming = null)
                if (_state.value.consent == EgressConsent.None) setConsent(EgressConsent.DownloadsOnly)
                start(pack)
            }

            RecognitionAction.CancelConfirm -> {
                local.value = local.value.copy(confirming = null)
            }

            is RecognitionAction.CancelPack -> {
                downloads.cancel(action.packId)
                languagePacks.markIdle(action.packId)
            }

            is RecognitionAction.RemovePack -> {
                viewModelScope.launch { languagePacks.remove(action.packId) }
            }

            is RecognitionAction.SetMobileData -> {
                viewModelScope.launch { privacy.update { it.copy(downloadOnMobileData = action.allowed) } }
            }

            RecognitionAction.DismissSideloadResult -> {
                local.value = local.value.copy(sideload = null)
            }

            else -> {
                viewModelScope.launch { updateSettings(action) }
            }
        }
    }

    /** Installs whatever the offered files complete, with no network; reports what happened. */
    fun sideload(files: List<PackSideloader.Offered>) {
        viewModelScope.launch {
            val outcome = languagePacks.sideload(files)
            local.value = local.value.copy(
                sideload = SideloadReport(outcome.installed, outcome.incomplete, outcome.unrecognised),
            )
        }
    }

    private fun request(packId: String) {
        val pack = _state.value.packs.firstOrNull { it.pack.id == packId }?.pack ?: return
        val mustAsk = _state.value.consent == EgressConsent.None || !pack.isSmall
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
