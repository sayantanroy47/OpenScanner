// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.model.TrashItemId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The automation settings the section shows. */
data class AutomationSettingsUiState(
    val enabled: Boolean = false,
    val includeText: Boolean = false,
    val outputFolder: String? = null,
    /** The known automation apps that are installed, in list order. */
    val installed: List<String> = emptyList(),
    /** The packages ticked to be told of events. */
    val eventPackages: List<String> = emptyList(),
)

/** Every change the Automation section can ask for. */
sealed interface AutomationSettingsAction {
    data class SetEnabled(val on: Boolean) : AutomationSettingsAction

    data class SetIncludeText(val on: Boolean) : AutomationSettingsAction

    data class SetEventPackage(val packageName: String, val on: Boolean) : AutomationSettingsAction

    /** The tree URI the person chose, or null to clear it. */
    data class SetOutputFolder(val uri: String?) : AutomationSettingsAction

    /** Makes a new key. The old one stops working at once and goes to Trash, with Undo (Y2). */
    data object RegenerateKey : AutomationSettingsAction
}

/** The state and the rules of the Automation section (M7 7.5, decision D10). The service keeps the rules; this maps them to the screen. */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AutomationSettingsViewModel(
    private val service: AutomationService,
) : ViewModel() {
    private val installed = MutableStateFlow<List<String>>(emptyList())

    // Declared before init, which may run a call that reports a failure.
    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Fires once for each change the person asked for that could not be written, so the screen can say so. */
    val failures: SharedFlow<Unit> = _failures.asSharedFlow()

    init {
        // A list of automation apps that cannot be read stays empty: nothing is shown as installed that is not known to be.
        viewModelScope.launch {
            guarded(onFailure = {}) { installed.value = service.installedKnownApps() }
        }
    }

    val state: StateFlow<AutomationSettingsUiState> = combine(service.settingsFlow, installed) { settings, apps ->
        AutomationSettingsUiState(
            enabled = settings.enabled,
            includeText = settings.includeText,
            outputFolder = settings.outputFolder,
            installed = apps,
            eventPackages = settings.eventPackages,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), AutomationSettingsUiState())

    fun onAction(action: AutomationSettingsAction) {
        viewModelScope.launch {
            guarded(onFailure = { _failures.tryEmit(Unit) }) {
                when (action) {
                    is AutomationSettingsAction.SetEnabled -> {
                        service.setEnabled(action.on)
                    }

                    is AutomationSettingsAction.SetIncludeText -> {
                        service.setIncludeText(action.on)
                    }

                    is AutomationSettingsAction.SetEventPackage -> {
                        service.setEventPackage(action.packageName, action.on)
                    }

                    is AutomationSettingsAction.SetOutputFolder -> {
                        service.setOutputFolder(action.uri)
                    }

                    AutomationSettingsAction.RegenerateKey -> {
                        _replacedKey.value = service.regenerateKey()
                    }
                }
            }
        }
    }

    /** The key to copy: the stored one, made on first use. */
    suspend fun keyForCopy(): String = service.keyForCopy()

    private val _replacedKey = MutableStateFlow<TrashItemId?>(null)

    /** The old key "Make a new key" just sent to Trash, for the snackbar's Undo; null once offered. */
    val replacedKey: StateFlow<TrashItemId?> = _replacedKey

    /** The snackbar's Undo: the old key is the key again. A plain suspend call, so it works after the screen has gone. */
    suspend fun undoNewKey(item: TrashItemId): Boolean = service.undoRegenerate(item)

    fun undoOffered() {
        _replacedKey.value = null
    }

    private companion object {
        const val STOP_AFTER_MILLIS = 5_000L
    }
}

/**
 * Runs one call the settings screen started. A cancelled coroutine is rethrown, as the screen has gone; any other exception goes to
 * [onFailure], so a write that fails is reported instead of ending the app.
 */
internal suspend fun guarded(onFailure: () -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        onFailure()
    }
}
