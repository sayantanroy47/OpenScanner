// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsLog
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    /** True when the record carries a counter-signature that holds (1.23-04). */
    val countersigned: Boolean = false,
    /** Where the signing key lives, as its attestation chain says (1.23-01). */
    val attestation: app.openscanner.core.evidence.AttestationCheck.Result =
        app.openscanner.core.evidence.AttestationCheck.Result.NONE,
    /** Why the document cannot be counter-signed now (a message key), or null when it can. */
    val counterSignBlocker: String? = null,
    /** True when signing waits for the person to confirm their screen lock; the screen asks and then signs again. */
    val needsUnlock: Boolean = false,
    /** A short outcome to show: "countersigned", or a failure's message key. */
    val messageKey: String? = null,
)

sealed interface VerifyAction {
    data object Recheck : VerifyAction

    /** Checks an evidence ZIP the person chose, opened from [input]. */
    data class CheckExport(val input: () -> InputStream?) : VerifyAction

    /** Signs the record a second time with the key that needs the screen lock (1.23-04). */
    data object Countersign : VerifyAction

    /** The screen lock was confirmed (true) or the person backed out (false). */
    data class Unlocked(val confirmed: Boolean) : VerifyAction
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
        private const val TAG = "VerifyViewModel"
    }

    private val state = MutableStateFlow(VerifyUiState())
    val uiState: StateFlow<VerifyUiState> = state

    /** The check that is running now; a new check cancels it so only the latest verdict reaches the screen. */
    private var checkJob: Job? = null

    init {
        recheck()
    }

    fun onAction(action: VerifyAction) {
        when (action) {
            VerifyAction.Recheck -> {
                recheck()
            }

            VerifyAction.Countersign -> {
                countersign()
            }

            is VerifyAction.Unlocked -> {
                state.update { it.copy(needsUnlock = false) }
                if (action.confirmed) countersign()
            }

            is VerifyAction.CheckExport -> {
                state.update { VerifyUiState(checking = true, ofExport = true) }
                launchCheck(failed = VerifyUiState(checking = false, hasRecord = false, ofExport = true)) {
                    // Opening a file the person chose can wait on a cloud provider, so it is not done on the main thread.
                    val input = withContext(Dispatchers.IO) { action.input() }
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
                            countersigned = verdict.countersigned,
                            attestation = verdict.attestation,
                        )
                    }
                }
            }
        }
    }

    /**
     * Runs one check at a time: a new check cancels the one still running, so a slow result for the document cannot
     * overwrite the export the person just chose, or the reverse. A check that throws shows [failed], the screen's
     * "no record" state, instead of crashing the process from a coroutine nothing catches.
     */
    private fun launchCheck(failed: VerifyUiState, block: suspend () -> Unit) {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w(TAG, "check failed (${failure::class.simpleName})")
                state.value = failed
            }
        }
    }

    private fun recheck(messageKey: String? = null) {
        state.update { VerifyUiState(checking = true) }
        launchCheck(failed = VerifyUiState(checking = false, hasRecord = false)) {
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
                    countersigned = verdict.countersigned,
                    attestation = verdict.attestation,
                    counterSignBlocker = if (verdict.countersigned) null else evidence.counterSignBlocker(documentId),
                    messageKey = messageKey,
                )
            }
        }
    }

    private fun countersign() {
        viewModelScope.launch {
            val result = evidence.countersign(documentId)
            val key = result.errorOrNull()?.messageKey
            when {
                result.isSuccess -> recheck(messageKey = "countersigned")
                key == "evidence_countersign_unlock" -> state.update { it.copy(needsUnlock = true, messageKey = null) }
                else -> state.update { it.copy(messageKey = key ?: "evidence_sign_failed") }
            }
        }
    }
}
