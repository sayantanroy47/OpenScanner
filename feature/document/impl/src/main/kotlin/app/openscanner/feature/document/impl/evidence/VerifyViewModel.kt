// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceProblem
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.InputStream

/** What the verify screen shows (M1 1.23-04): what was checked, and what it found. */
data class VerifyUiState(
    val checking: Boolean = true,
    /** False when there is no record to check: the document was never sealed, or the file chosen is not an evidence export. */
    val hasRecord: Boolean = true,
    val valid: Boolean = false,
    val problems: List<EvidenceProblem> = emptyList(),
    val manifest: EvidenceManifest? = null,
    /** True when the signing key is this phone's own; null when that could not be said (an export from elsewhere). */
    val signedByThisPhone: Boolean? = null,
    /** True while the result is of a file the person chose, not of the document the screen opened on. */
    val ofExport: Boolean = false,
)

sealed interface VerifyAction {
    data object Recheck : VerifyAction

    /** Checks an evidence ZIP the person chose, opened from [input]. */
    data class CheckExport(val input: () -> InputStream?) : VerifyAction
}

/**
 * The verify screen's state (M1 1.23-04): the record of a document in the library checked against its originals as they are on
 * disk now, or an evidence export the person picked checked against the hashes inside it.
 */
@AssistedInject
class VerifyViewModel(
    @Assisted private val documentId: DocumentId,
    private val evidence: EvidenceService,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(VerifyViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): VerifyViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("VerifyViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): VerifyViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}
    }

    private val state = MutableStateFlow(VerifyUiState())
    val uiState: StateFlow<VerifyUiState> = state

    init {
        recheck()
    }

    fun onAction(action: VerifyAction) {
        when (action) {
            VerifyAction.Recheck -> {
                recheck()
            }

            is VerifyAction.CheckExport -> {
                state.update { VerifyUiState(checking = true, ofExport = true) }
                viewModelScope.launch {
                    val input = action.input()
                    val verdict = input?.use { evidence.verifyExport(it) }
                    state.value = if (verdict == null) {
                        VerifyUiState(checking = false, hasRecord = false, ofExport = true)
                    } else {
                        VerifyUiState(
                            checking = false,
                            valid = verdict.valid,
                            problems = verdict.problems,
                            manifest = verdict.manifest,
                            signedByThisPhone = verdict.keyFingerprint?.equals(evidence.ownKeyFingerprint(), true),
                            ofExport = true,
                        )
                    }
                }
            }
        }
    }

    private fun recheck() {
        state.update { VerifyUiState(checking = true) }
        viewModelScope.launch {
            val verdict = evidence.verify(documentId)
            state.value = if (verdict == null) {
                VerifyUiState(checking = false, hasRecord = false)
            } else {
                VerifyUiState(
                    checking = false,
                    valid = verdict.valid,
                    problems = verdict.problems,
                    manifest = verdict.manifest,
                    signedByThisPhone = verdict.keyFingerprint?.equals(evidence.ownKeyFingerprint(), true),
                )
            }
        }
    }
}
