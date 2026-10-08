// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Text-recognition settings state (M1 task 1.2-07, FR-OCR-001, FR-OCR-005).
 *
 * Same shape as `AppearanceViewModel` and `ScanningViewModel` — a store, a `StateFlow` and an `onAction` — with
 * one addition: it also exposes the **installed packs**, because the section's whole subject is which
 * languages this device can actually read.
 *
 * ## Two different questions, kept apart
 *
 * [RecognitionSettings.languageTags] is what the *user chose*; `LanguagePackManager.registry` is what this
 * *device has*. They are not the same list and conflating them is the bug this split avoids: a user can choose
 * Japanese on a phone that has never downloaded it, and the section has to say so rather than silently
 * recognising nothing. The registry's own `statuses()` carries exactly that distinction — `AVAILABLE` versus
 * `INSTALLED` versus `UNSUPPORTED` — so this passes it through rather than flattening it.
 */
sealed interface RecognitionAction {
    data class SetEnabled(val enabled: Boolean) : RecognitionAction
    data class AddLanguage(val tag: String) : RecognitionAction
    data class RemoveLanguage(val tag: String) : RecognitionAction
    data class SetReuseRelatedScripts(val reuse: Boolean) : RecognitionAction
}

/** What the section renders: the user's choice, and what the device can do about it. */
data class RecognitionUiState(
    val settings: RecognitionSettings = RecognitionSettings.Default,
    val packs: List<LanguagePackStatus> = emptyList(),
) {
    /** The packs that are on the device and usable. */
    val installed: List<LanguagePackStatus> get() = packs.filter { it.state == PackState.INSTALLED }

    /** The languages shown as active: the user's choice, or the device's own when they have not chosen. */
    val activeTags: List<String> get() = settings.languageTags
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RecognitionViewModel(
    private val factory: SettingsStoreFactory,
    languagePacks: LanguagePackManager,
) : ViewModel() {
    private val store = factory.create(
        name = "recognition",
        serializer = RecognitionSettings.serializer(),
        default = RecognitionSettings.Default,
    )

    private val _state = MutableStateFlow(RecognitionUiState())
    val state: StateFlow<RecognitionUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(store.flow, languagePacks.registry) { settings, registry ->
                RecognitionUiState(settings = settings, packs = registry.statuses())
            }.collect { _state.value = it }
        }
        // The store's own first emission may be a frame away; seeding from `get()` means the section does not
        // render the defaults and then correct itself.
        viewModelScope.launch { _state.value = _state.value.copy(settings = store.get()) }
    }

    fun onAction(action: RecognitionAction) {
        viewModelScope.launch {
            store.update { current ->
                when (action) {
                    is RecognitionAction.SetEnabled -> {
                        current.copy(enabled = action.enabled)
                    }

                    // The bound is enforced here rather than only in the UI: a chip row that refuses the fourth
                    // tap is a UI rule, and a fourth tag reaching the store from anywhere else would make the
                    // recognisers download a model nothing asked for.
                    is RecognitionAction.AddLanguage -> {
                        if (
                            action.tag in current.languageTags ||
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

                    is RecognitionAction.SetReuseRelatedScripts -> {
                        current.copy(reuseRelatedScripts = action.reuse)
                    }
                }
            }
        }
    }
}
