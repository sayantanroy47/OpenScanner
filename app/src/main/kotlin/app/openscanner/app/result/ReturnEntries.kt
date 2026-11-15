// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppContainer
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ReturnRoute
import app.openscanner.core.ui.osScreenViewModel
import kotlinx.coroutines.launch

/**
 * The return screen as a destination (M1 1.13-05).
 *
 * Installed by hand beside the contributed installers: it needs the scan request the activity is serving and the container's
 * export and delivery, which are the shell's own and not something a feature contributes.
 */
class ReturnEntries(private val container: AppContainer) : EntryInstaller {
    override val order: Int = 170

    override fun EntryProviderScope<NavKey>.install() {
        entry<ReturnRoute> { route ->
            val activity = hostOf(LocalContext.current)
            val request = activity?.request
            if (activity != null && request != null) {
                ReturnDestination(container, activity, DocumentId(route.documentId), request)
            }
        }
    }
}

/** The scan-for-result activity this composition is shown in; the composition's context is often a wrapper around it. */
private fun hostOf(context: android.content.Context): ScanForResultActivity? =
    generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<ScanForResultActivity>()
        .firstOrNull()

@Composable
private fun ReturnDestination(
    container: AppContainer,
    activity: ScanForResultActivity,
    documentId: DocumentId,
    request: ScanIntentRequest,
) {
    val context = LocalContext.current
    val delivery = remember(context) { ScanResultDelivery(context.applicationContext) }
    val viewModel = osScreenViewModel(key = "return-${documentId.value}") {
        ReturnViewModel(documentId, request, container.documentRepository, container.exportDocument, delivery)
    }
    val cancel: () -> Unit = {
        val state = viewModel.uiState.value
        // Cancel is not offered while a send runs (R15b-002); the same guard answers the system Back below.
        if (state.canCancel) {
            // Nothing was handed over. A scan the person did not ask to keep goes to the Trash, where it can still be restored,
            // rather than staying in the library with no sign of where it came from. The app's scope outlives this activity.
            if (!state.keepCopy) {
                container.applicationScope.launch { container.documentRepository.trash(documentId) }
            }
            // A failed export is answered as one, so the caller does not read the cancel as the person's choice.
            if (state.failed) activity.finishWith(viewModel.failureResult()) else activity.cancel()
        }
    }
    // Back on this sheet is the same as Cancel. Without this, the back press finished the activity with the scan still in the library
    // (R15b-003): the review's stack holds only this entry, so no navigation takes the press.
    BackHandler(onBack = cancel)
    ReturnScreen(
        viewModel = viewModel,
        callerName = activity.callerLabel,
        onSend = { answer -> activity.finishWith(answer) },
        onCancel = cancel,
    )
}
