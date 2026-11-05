// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceProblem
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.feature.document.impl.R
import java.util.Locale

/**
 * Checking evidence (M1 1.23-04, FR-SEC-005): does this record still hold?
 *
 * For a document in the library it re-hashes every original as it is on disk now and checks the signature over the manifest;
 * **Check an export** does the same for an evidence ZIP the person chooses, which is how a file that came from someone else is
 * checked - against its own hashes and its own key, with the phone's key named when it happens to be the one that signed it.
 * The answer is "holds" or "does not hold" with the plain reasons, never a bare tick.
 */
@Composable
fun VerifyScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<VerifyViewModel>(
        key = "verify-${documentId.value}",
        extras = verifyExtras(documentId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.onAction(
                VerifyAction.CheckExport {
                    runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                },
            )
        }
    }
    // The counter-signature's key signs only just after the screen lock is confirmed: the system's own lock screen asks.
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onAction(VerifyAction.Unlocked(result.resultCode == android.app.Activity.RESULT_OK))
    }
    val unlockTitle = stringResource(R.string.os_feature_document_impl_verify_unlock_title)
    val unlockMessage = stringResource(R.string.os_feature_document_impl_verify_unlock_message)
    LaunchedEffect(state.needsUnlock) {
        if (!state.needsUnlock) return@LaunchedEffect
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)

        @Suppress("DEPRECATION")
        val intent = keyguard?.createConfirmDeviceCredentialIntent(unlockTitle, unlockMessage)
        if (intent != null) unlock.launch(intent) else viewModel.onAction(VerifyAction.Unlocked(false))
    }
    VerifyContent(
        state = state,
        onBack = onBack,
        onShare = onShare,
        onCountersign = { viewModel.onAction(VerifyAction.Countersign) },
        onCheckExport = { picker.launch(arrayOf("application/zip", "application/octet-stream")) },
        onRecheck = { viewModel.onAction(VerifyAction.Recheck) },
        modifier = modifier,
    )
}

@Composable
internal fun VerifyContent(
    state: VerifyUiState,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onCheckExport: () -> Unit,
    onRecheck: () -> Unit,
    modifier: Modifier = Modifier,
    onCountersign: () -> Unit = {},
) {
    OsScreen(
        // Pads its own bottom (see its navigationBarsPadding), so the frame does not add the bar again.
        padNavigationBar = false,
        title = stringResource(R.string.os_feature_document_impl_verify_title),
        subtitle = stringResource(
            if (state.ofExport) {
                R.string.os_feature_document_impl_verify_of_export
            } else {
                R.string.os_feature_document_impl_verify_of_document
            },
        ),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Box(contentModifier.fillMaxSize()) {
            if (state.checking) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = OsTheme.colors.accent)
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Verdict(state)
                    state.manifest?.let { Details(it, state.signedByThisPhone, state.attestation) }
                    Countersignature(state, onCountersign)
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_document_impl_verify_share),
                        onClick = onShare,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_document_impl_verify_check_export),
                        onClick = onCheckExport,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.ofExport) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_document_impl_verify_check_document),
                            onClick = onRecheck,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The counter-signature (M1 1.23-04): whether the record carries one, and a way to add it. Adding it asks for the screen lock,
 * because what it says is "the person who could unlock this phone approved this record".
 */
@Composable
private fun Countersignature(state: VerifyUiState, onCountersign: () -> Unit) {
    if (!state.hasRecord) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(
                if (state.countersigned) {
                    R.string.os_feature_document_impl_verify_countersigned
                } else {
                    R.string.os_feature_document_impl_verify_not_countersigned
                },
            ),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
        )
        val blocker = state.counterSignBlocker
        if (!state.countersigned && !state.ofExport && state.valid) {
            if (blocker == null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_document_impl_verify_countersign),
                    onClick = onCountersign,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = stringResource(
                        if (blocker == "evidence_countersign_no_lock") {
                            R.string.os_feature_document_impl_verify_countersign_no_lock
                        } else {
                            R.string.os_feature_document_impl_verify_countersign_unavailable
                        },
                    ),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        state.messageKey?.let { key ->
            Text(
                text = stringResource(
                    if (key == "countersigned") {
                        R.string.os_feature_document_impl_verify_countersign_done
                    } else {
                        R.string.os_feature_document_impl_verify_countersign_failed
                    },
                ),
                color = if (key == "countersigned") OsTheme.colors.inkMuted else OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Verdict(state: VerifyUiState) {
    val good = state.hasRecord && state.valid
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Icon(
                imageVector = if (good) OsIcons.Check else OsIcons.Warning,
                contentDescription = null,
                tint = if (good) OsTheme.colors.success else OsTheme.colors.warning,
            )
            Text(
                text = stringResource(
                    when {
                        !state.hasRecord -> R.string.os_feature_document_impl_verify_no_record
                        good -> R.string.os_feature_document_impl_verify_holds
                        else -> R.string.os_feature_document_impl_verify_fails
                    },
                ),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (state.hasRecord && good) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_verify_holds_detail),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        for (problem in state.problems) {
            Text(
                text = problemText(problem),
                color = OsTheme.colors.warning,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        // Integrity and trust are different facts: an intact record can still come from a key whose chain does not hold (A8b-020).
        if (state.hasRecord && chainWarning(state.attestation)) {
            androidx.compose.foundation.layout.Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(
                    imageVector = OsIcons.Warning,
                    contentDescription = null,
                    tint = OsTheme.colors.warning,
                )
                Text(
                    text = stringResource(R.string.os_feature_document_impl_verify_chain_warning),
                    color = OsTheme.colors.warning,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * Whether the verdict carries the warning that the key's certificate chain does not hold (A8b-020): the chain is broken, or it is
 * not rooted in Google's roots. A record with no chain at all is not warned about here, as it was never claimed to be in hardware.
 */
internal fun chainWarning(attestation: app.openscanner.core.evidence.AttestationCheck.Result): Boolean =
    attestation == app.openscanner.core.evidence.AttestationCheck.Result.INVALID ||
        attestation == app.openscanner.core.evidence.AttestationCheck.Result.OTHER_ROOT

@Composable
private fun problemText(problem: EvidenceProblem): String = when (problem) {
    EvidenceProblem.CounterSignatureInvalid -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_countersign)
    }

    EvidenceProblem.ManifestUnreadable -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_manifest)
    }

    is EvidenceProblem.UnsupportedVersion -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_version, problem.version)
    }

    EvidenceProblem.SignatureInvalid -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_signature)
    }

    EvidenceProblem.UnexpectedKey -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_key)
    }

    is EvidenceProblem.PageMissing -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_missing, pageNumberOf(problem.file))
    }

    is EvidenceProblem.PageChanged -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_changed, pageNumberOf(problem.file))
    }

    is EvidenceProblem.PageExtra -> {
        stringResource(R.string.os_feature_document_impl_verify_problem_extra, pageNumberOf(problem.file))
    }
}

/**
 * The page a record names by its file: `pages/page-003.jpg` and `added/page-4.jpg` are pages 3 and 4. The screen says the page, not
 * the file's path inside the record; a name that is not of that shape is shown as it is.
 */
internal fun pageNumberOf(file: String): String =
    PAGE_FILE.find(file)?.groupValues?.get(1)?.toIntOrNull()?.toString() ?: file

private val PAGE_FILE = Regex("""page-(\d+)\.jpg$""")

/** When the record was signed, in the phone's own words for a day and a clock time; the text as it is when it does not read as a time. */
private fun signedAtText(createdAt: String): String = runCatching {
    OsDates.dayMonthClock(OsDates.at(java.time.Instant.parse(createdAt).toEpochMilli()))
}.getOrDefault(createdAt)

@Composable
private fun Details(
    manifest: EvidenceManifest,
    ownKey: Boolean?,
    attestation: app.openscanner.core.evidence.AttestationCheck.Result =
        app.openscanner.core.evidence.AttestationCheck.Result.NONE,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The time is the phone's own clock, not a time-stamp authority's: the line says so (A8b-019).
        Line(
            R.string.os_feature_document_impl_verify_signed_at,
            stringResource(R.string.os_feature_document_impl_verify_signed_phone_clock, signedAtText(manifest.createdAt)),
        )
        Line(R.string.os_feature_document_impl_verify_pages, manifest.pages.size.toString())
        Line(
            R.string.os_feature_document_impl_verify_device,
            "${manifest.device.manufacturer} ${manifest.device.model}",
        )
        Line(
            R.string.os_feature_document_impl_verify_app,
            "${manifest.app.name} ${manifest.app.version}",
        )
        // The coordinates keep their point and the unit comes from the strings, so the line reads in the phone's language.
        val place = manifest.location?.let {
            stringResource(
                R.string.os_feature_document_impl_verify_place_value,
                String.format(Locale.ROOT, "%.5f", it.latitude),
                String.format(Locale.ROOT, "%.5f", it.longitude),
                String.format(Locale.ROOT, "%.0f", it.accuracyMeters),
            )
        }
        Line(
            R.string.os_feature_document_impl_verify_place,
            place ?: stringResource(R.string.os_feature_document_impl_verify_place_none),
        )
        ownKey?.let {
            Line(
                R.string.os_feature_document_impl_verify_key,
                stringResource(
                    if (it) {
                        R.string.os_feature_document_impl_verify_key_this
                    } else {
                        R.string.os_feature_document_impl_verify_key_other
                    },
                ),
            )
        }
        // Where the key lives, as its certificate chain says: Google's roots ship with the app (1.23-01).
        Line(
            R.string.os_feature_document_impl_verify_hardware,
            stringResource(
                when (attestation) {
                    app.openscanner.core.evidence.AttestationCheck.Result.GOOGLE_ROOT -> {
                        R.string.os_feature_document_impl_verify_hardware_google
                    }

                    app.openscanner.core.evidence.AttestationCheck.Result.OTHER_ROOT -> {
                        R.string.os_feature_document_impl_verify_hardware_other
                    }

                    app.openscanner.core.evidence.AttestationCheck.Result.NONE -> {
                        R.string.os_feature_document_impl_verify_hardware_none
                    }

                    app.openscanner.core.evidence.AttestationCheck.Result.INVALID -> {
                        R.string.os_feature_document_impl_verify_hardware_invalid
                    }
                },
            ),
        )
    }
}

@Composable
private fun Line(label: Int, value: String) {
    Column {
        Text(
            text = stringResource(label),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelSmall,
        )
        Text(text = value, color = OsTheme.colors.ink, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun verifyExtras(documentId: DocumentId): CreationExtras = MutableCreationExtras().apply {
    set(VerifyViewModel.DOCUMENT_ID, documentId)
}
