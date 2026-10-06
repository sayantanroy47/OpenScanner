package app.openscanner.feature.settings.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.ThemeMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Appearance settings state (FR-UX-018).
 *
 * The screen's whole job is to write these values: the theme and glass resolvers read them, so a
 * change applies immediately without the screen knowing how a theme is drawn.
 */
sealed interface AppearanceAction {
    data class SetThemeMode(val mode: ThemeMode) : AppearanceAction
    data class SetGlassTier(val tier: GlassTierPreference) : AppearanceAction
    data class SetReduceMotion(val reduce: Boolean) : AppearanceAction
    data class SetHaptics(val enabled: Boolean) : AppearanceAction
}

@Inject
@ContributesIntoSet(AppScope::class)
@ViewModelKey(AppearanceViewModel::class)
class AppearanceViewModel(
    factory: SettingsStoreFactory,
) : ViewModel() {
    private val store = factory.create(
        name = "appearance",
        serializer = AppearanceSettings.serializer(),
        default = AppearanceSettings.Default,
    )

    private val _state = MutableStateFlow(AppearanceSettings.Default)
    val state: StateFlow<AppearanceSettings> = _state.asStateFlow()

    init {
        viewModelScope.launch { _state.value = store.get() }
        viewModelScope.launch { store.flow.collect { _state.value = it } }
    }

    fun onAction(action: AppearanceAction) {
        viewModelScope.launch {
            store.update { current ->
                when (action) {
                    is AppearanceAction.SetThemeMode -> current.copy(themeMode = action.mode.id)
                    is AppearanceAction.SetGlassTier -> current.copy(glassTier = action.tier.id)
                    is AppearanceAction.SetReduceMotion -> current.copy(reduceMotion = action.reduce)
                    is AppearanceAction.SetHaptics -> current.copy(hapticsEnabled = action.enabled)
                }
            }
        }
    }
}

/** Reads the appearance settings without writing them; used by the design gallery. */
@Composable
internal fun appearanceOrDefault(settings: AppearanceSettings): AppearanceSettings = settings
