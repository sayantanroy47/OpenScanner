// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.scanning.ScanningSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Scanning settings state (M1 task 1.2-07, FR-CAP-003, FR-CAP-011).
 *
 * The camera's half of Settings. It follows `AppearanceViewModel`'s shape exactly — a `SettingsStoreFactory`
 * store, a `StateFlow` of the settings, and an `onAction` — so there is one way a settings section works in
 * this app rather than one per feature.
 */
sealed interface ScanningAction {
    data class SetAutoCapture(val enabled: Boolean) : ScanningAction
    data class SetAutoCaptureMillis(val millis: Int) : ScanningAction
    data class SetShutterSound(val enabled: Boolean) : ScanningAction
    data class SetRememberTorch(val enabled: Boolean) : ScanningAction
    data class SetHandsFreeIntervalMillis(val millis: Int) : ScanningAction

    /** The filter a Document-mode page starts on (A1c-017). */
    data class SetDefaultFilter(val filterId: String) : ScanningAction

    /** Whether Document mode offers the codes it sees in the picture (G-003). */
    data class SetNoticeCodes(val enabled: Boolean) : ScanningAction
    data class SetContinuousMode(val enabled: Boolean) : ScanningAction
    data class SetCheckCrop(val enabled: Boolean) : ScanningAction
    data class SetSplitAtSeparators(val enabled: Boolean) : ScanningAction
    data class SetDropBlankBacks(val enabled: Boolean) : ScanningAction
    data class SetEvidenceStamp(val enabled: Boolean) : ScanningAction
    data class SetBarcodeHistory(val enabled: Boolean) : ScanningAction

    /** A sheet of [count] ASN labels was printed: the next one starts after it. */
    data class AsnLabelsPrinted(val count: Int) : ScanningAction
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ScanningViewModel(
    private val factory: SettingsStoreFactory,
) : ViewModel() {
    private val store = factory.create(
        name = "scanning",
        serializer = ScanningSettings.serializer(),
        default = ScanningSettings.Default,
    )

    private val _state = MutableStateFlow(ScanningSettings.Default)
    val state: StateFlow<ScanningSettings> = _state.asStateFlow()

    init {
        // The window is shown as the camera uses it: a 3.2 s stored under the old default reads as the new one (A1-011).
        viewModelScope.launchSafely("ScanningViewModel.init") { _state.value = store.get().withCurrentDwell() }
        viewModelScope.launchSafely("ScanningViewModel.init") { store.flow.collect { _state.value = it.withCurrentDwell() } }
    }

    /**
     * Takes the next [count] ASN label numbers and returns the first, in one write to the store: the numbers come from the
     * stored counter, not from [state], which still holds the defaults until the store has been read, and two taps in a
     * row get two runs of numbers rather than the same run twice and a double advance.
     */
    suspend fun reserveAsnLabels(count: Int): Long {
        var first = 0L
        store.update { current ->
            first = current.nextAsnLabel
            current.copy(nextAsnLabel = current.nextAsnLabel + count)
        }
        return first
    }

    /** Gives back the run [reserveAsnLabels] took when its sheet was never made, unless later numbers were taken since. */
    suspend fun releaseAsnLabels(first: Long, count: Int) {
        store.update { current ->
            if (current.nextAsnLabel == first + count) current.copy(nextAsnLabel = first) else current
        }
    }

    fun onAction(action: ScanningAction) {
        viewModelScope.launchSafely("ScanningViewModel.onAction") {
            store.update { current ->
                when (action) {
                    is ScanningAction.SetAutoCapture -> {
                        current.copy(autoCapture = action.enabled)
                    }

                    is ScanningAction.SetAutoCaptureMillis -> {
                        // Marked as written under today's defaults, so a 3.2 s chosen here is never mistaken for the old default.
                        current.withCurrentDwell()
                            .copy(autoCaptureMillis = action.millis.coerceIn(ScanningSettings.AUTO_CAPTURE_RANGE))
                    }

                    is ScanningAction.SetShutterSound -> {
                        current.copy(shutterSound = action.enabled)
                    }

                    is ScanningAction.SetContinuousMode -> {
                        current.copy(continuousMode = action.enabled)
                    }

                    is ScanningAction.SetCheckCrop -> {
                        current.copy(checkCropAfterShot = action.enabled)
                    }

                    is ScanningAction.SetSplitAtSeparators -> {
                        current.copy(splitAtSeparators = action.enabled)
                    }

                    is ScanningAction.SetDropBlankBacks -> {
                        current.copy(dropBlankBacks = action.enabled)
                    }

                    is ScanningAction.SetEvidenceStamp -> {
                        current.copy(evidenceStamp = action.enabled)
                    }

                    is ScanningAction.SetBarcodeHistory -> {
                        current.copy(barcodeHistory = action.enabled)
                    }

                    is ScanningAction.AsnLabelsPrinted -> {
                        current.copy(nextAsnLabel = current.nextAsnLabel + action.count)
                    }

                    is ScanningAction.SetRememberTorch -> {
                        current.copy(rememberTorch = action.enabled)
                    }

                    is ScanningAction.SetHandsFreeIntervalMillis -> {
                        current.copy(
                            handsFreeIntervalMillis = action.millis.coerceIn(ScanningSettings.HANDS_FREE_RANGE),
                        )
                    }

                    is ScanningAction.SetDefaultFilter -> {
                        current.copy(defaultFilterId = action.filterId)
                    }

                    is ScanningAction.SetNoticeCodes -> {
                        current.copy(noticeCodes = action.enabled)
                    }
                }
            }
        }
    }
}
