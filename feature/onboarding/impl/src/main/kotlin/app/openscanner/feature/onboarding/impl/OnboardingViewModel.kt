// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.impl

import androidx.lifecycle.ViewModel
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where the first-run screens are (M1 1.25-01). */
data class OnboardingUiState(
    val page: Int = 0,
    /** True once the person allowed the camera here or already had. */
    val cameraAllowed: Boolean = false,
) {
    val isLast: Boolean get() = page >= PAGES - 1

    companion object {
        /** The privacy promise, the camera permission, a first scan: at most three, as the plan says. */
        const val PAGES = 3
    }
}

sealed interface OnboardingAction {
    data object Next : OnboardingAction

    data object Previous : OnboardingAction

    data class CameraAnswered(val allowed: Boolean) : OnboardingAction
}

/**
 * The first-run flow (M1 1.25-01, FR-UX-012): three screens, each of which can be left at once, and a flag that says they have
 * been seen.
 *
 * Finishing and skipping both write the flag, so a person who skips is never asked again; there is no way back into the screens
 * short of clearing the app's data, which is what "shown once" means.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class OnboardingViewModel(
    factory: SettingsStoreFactory,
) : ViewModel() {
    private val store = factory.create(
        name = OnboardingSettings.STORE,
        serializer = OnboardingSettings.serializer(),
        default = OnboardingSettings.Default,
    )

    private val state = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = state.asStateFlow()

    fun onAction(action: OnboardingAction) {
        when (action) {
            OnboardingAction.Next -> state.update { it.copy(page = it.page.next()) }
            OnboardingAction.Previous -> state.update { it.copy(page = (it.page - 1).coerceAtLeast(0)) }
            is OnboardingAction.CameraAnswered -> state.update { it.copy(cameraAllowed = action.allowed) }
        }
    }

    private fun Int.next(): Int = (this + 1).coerceAtMost(OnboardingUiState.PAGES - 1)

    /** Writes that the screens were seen. Suspending, so the caller leaves only once it is on disk. */
    suspend fun markDone() {
        store.update { it.copy(done = true) }
    }
}
