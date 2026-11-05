// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.ThemeMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Appearance settings state (FR-UX-018).
 *
 * The screen's whole job is to write these values: the theme and glass resolvers read them, so a
 * change applies immediately without the screen knowing how a theme is drawn.
 */
sealed interface AppearanceAction {
    data class SetThemeMode(val mode: ThemeMode) : AppearanceAction
    data class SetThemeFamily(val familyId: String) : AppearanceAction
    data class SetGlassTier(val tier: GlassTierPreference) : AppearanceAction
    data class SetReduceMotion(val reduce: Boolean) : AppearanceAction
    data class SetHaptics(val enabled: Boolean) : AppearanceAction
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AppearanceViewModel(
    private val factory: SettingsStoreFactory,
) : ViewModel() {
    private val store = factory.create(
        name = "appearance",
        serializer = AppearanceSettings.serializer(),
        default = AppearanceSettings.Default,
    )

    private val _state = MutableStateFlow(AppearanceSettings.Default)
    val state: StateFlow<AppearanceSettings> = _state.asStateFlow()

    init {
        viewModelScope.launchSafely("AppearanceViewModel.init") { _state.value = store.get() }
        viewModelScope.launchSafely("AppearanceViewModel.init") { store.flow.collect { _state.value = it } }
    }

    fun onAction(action: AppearanceAction) {
        viewModelScope.launchSafely("AppearanceViewModel.onAction") {
            store.update { current ->
                when (action) {
                    is AppearanceAction.SetThemeMode -> current.copy(themeMode = action.mode.id)
                    is AppearanceAction.SetThemeFamily -> current.copy(themeFamily = action.familyId)
                    is AppearanceAction.SetGlassTier -> current.copy(glassTier = action.tier.id)
                    is AppearanceAction.SetReduceMotion -> current.copy(reduceMotion = action.reduce)
                    is AppearanceAction.SetHaptics -> current.copy(hapticsEnabled = action.enabled)
                }
            }
        }
    }
}
