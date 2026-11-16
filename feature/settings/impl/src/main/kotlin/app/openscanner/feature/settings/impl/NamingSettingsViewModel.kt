// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.naming.NamingSettings
import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.naming.NamingTemplate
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
import java.time.LocalDate
import java.util.Locale

/** The templates the editor offers as one tap (FR-AI-003). The first is the app's default. */
enum class NamingPreset(val template: String) {
    DATE_ISSUER(NamingTemplate.DEFAULT),
    ISSUER_DATE("{issuer|title|firstline} {date:yyyy-MM-dd}"),
    DATE_TITLE("{date:yyyy-MM-dd} {title|firstline}"),
    DATE_ISSUER_NUMBER("{date:yyyy-MM-dd} {issuer|title|firstline} {counter:2}"),
}

/** What the naming section shows. [template] is the text in the field, saved or not; [problems] say why it is not saved yet. */
data class NamingSettingsState(
    val enabled: Boolean = true,
    val template: String = NamingTemplate.DEFAULT,
    val preset: NamingPreset? = NamingPreset.DATE_ISSUER,
    val problems: List<NamingTemplate.Problem> = emptyList(),
    /** The name the example document gets, or null when the text has a problem or the example gives no name. */
    val preview: String? = null,
)

sealed interface NamingSettingsAction {
    data class SetEnabled(val enabled: Boolean) : NamingSettingsAction
    data class EditTemplate(val text: String) : NamingSettingsAction
    data class PickPreset(val preset: NamingPreset) : NamingSettingsAction
    data object UseDefault : NamingSettingsAction
}

/**
 * The editor's rules, apart from the screen and the store (M1 2.3-01).
 *
 * A template is saved only while it has no problem: a broken one stays in the field, with what is wrong, and the document
 * keeps naming itself with the last good template. The preview names an example document, with the same facts a real one
 * would carry, so the person sees what their template does before a document is named with it.
 */
object NamingEditor {
    /** The example document the preview names. It is a made-up document, and it says so on the screen. */
    val EXAMPLE = NamingFacts(
        date = LocalDate.of(2026, 10, 17),
        issuer = "Acme Ltd",
        title = "Lease renewal",
        firstLine = "Acme Ltd",
    )

    fun state(saved: NamingSettings, draft: String?, locale: Locale): NamingSettingsState {
        val text = draft ?: saved.template ?: NamingTemplate.DEFAULT
        val problems = NamingTemplate.problems(text)
        return NamingSettingsState(
            enabled = saved.enabled,
            template = text,
            preset = NamingPreset.entries.firstOrNull { it.template == text },
            problems = problems,
            preview = if (problems.isEmpty()) NamingTemplate.render(text, EXAMPLE, locale) else null,
        )
    }

    /** What is saved for [template]: null (the default) when it is the default, so a fresh install and a reset match. */
    fun stored(template: String): String? = template.takeIf { it != NamingTemplate.DEFAULT }
}

/**
 * The automatic-naming settings (M1 2.3-01, FR-AI-003): whether documents are named, and with which template.
 *
 * Carried by `@Inject`/`@ViewModelKey` like the other settings screens, and its store is the feature's own file, `naming.json`.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class NamingSettingsViewModel(
    private val factory: SettingsStoreFactory,
) : ViewModel() {
    /** The language the preview is written in: the device's, read as the preview is made so a change of language shows. */
    private val locale: Locale get() = Locale.getDefault()

    private val store = factory.create(
        name = "naming",
        serializer = NamingSettings.serializer(),
        default = NamingSettings.Default,
    )

    private val saved = MutableStateFlow(NamingSettings.Default)

    /** The text the person is typing, while it is not a template the app can save. Null when the field shows the saved one. */
    private val draft = MutableStateFlow<String?>(null)

    val state: StateFlow<NamingSettingsState> = combine(saved, draft) { current, text ->
        NamingEditor.state(current, text, locale)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS),
        initialValue = NamingEditor.state(NamingSettings.Default, null, locale),
    )

    init {
        viewModelScope.launchSafely("NamingSettingsViewModel.init") {
            saved.value = store.get()
            store.flow.collect { saved.value = it }
        }
    }

    fun onAction(action: NamingSettingsAction) {
        when (action) {
            is NamingSettingsAction.SetEnabled -> {
                viewModelScope.launchSafely("NamingSettingsViewModel.onAction") {
                    store.update { it.copy(enabled = action.enabled) }
                }
            }

            is NamingSettingsAction.EditTemplate -> {
                edit(action.text)
            }

            is NamingSettingsAction.PickPreset -> {
                edit(action.preset.template)
            }

            NamingSettingsAction.UseDefault -> {
                draft.value = NamingTemplate.DEFAULT
                viewModelScope.launchSafely("NamingSettingsViewModel.onAction") { store.update { it.copy(template = null) } }
            }
        }
    }

    /**
     * Shows [text] at once, and saves it when it is a usable template. A template with a problem stays as the draft, with its
     * problem written under it, and is not saved. The draft is what the field shows, so a keystroke is never reverted while the
     * save is still on its way to the store.
     */
    private fun edit(text: String) {
        draft.value = text
        if (NamingTemplate.problems(text).isNotEmpty()) return
        val stored = NamingEditor.stored(text)
        viewModelScope.launchSafely("NamingSettingsViewModel.edit") { store.update { it.copy(template = stored) } }
    }

    private companion object {
        const val STOP_AFTER_MILLIS = 5_000L
    }
}
