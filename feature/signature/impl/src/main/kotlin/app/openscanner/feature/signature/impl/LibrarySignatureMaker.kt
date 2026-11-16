// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.feature.signature.api.MadeSignature
import app.openscanner.feature.signature.api.SignatureMaker
import app.openscanner.feature.signature.api.SignatureMakerMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.openscanner.feature.signature.impl.R as SignatureR

/**
 * The signature maker other features use (R.6 gap, R.14d2): the same pad and typed name the signature layer's maker shows, kept in the
 * library through [SignatureSaver]. Fill and sign reaches it through [SignatureMaker], so the viewer depends on the contract only.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class LibrarySignatureMaker(
    private val saver: SignatureSaver,
) : SignatureMaker {
    @Composable
    override fun Maker(
        kind: SignatureKind,
        mode: SignatureMakerMode,
        onMade: (MadeSignature) -> Unit,
        modifier: Modifier,
    ) {
        StandaloneSignatureMaker(kind = kind, mode = mode, keep = saver::make, onMade = onMade, modifier = modifier)
    }
}

/** Why the stand-alone maker could not keep what was made. Said in place, under the pad. */
internal enum class MakerProblem {
    NO_INK,
    UNREADABLE,
    FAILED,
}

/** The problem an outcome leaves to say, or null when the signature was kept. */
internal fun problemOf(outcome: MakeOutcome): MakerProblem? = when (outcome) {
    is MakeOutcome.Kept -> null
    MakeOutcome.NoInk -> MakerProblem.NO_INK
    MakeOutcome.Unreadable -> MakerProblem.UNREADABLE
}

/**
 * The pad or the typed name, with Save at its foot (FR-SIG-001). While a signature is being kept Save is off, so one tap keeps one entry.
 * A failure is said in place and the pad stays open; nothing was kept.
 */
@Composable
internal fun StandaloneSignatureMaker(
    kind: SignatureKind,
    mode: SignatureMakerMode,
    keep: suspend (SignatureKind, MakerInput) -> MakeOutcome,
    onMade: (MadeSignature) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val made by rememberUpdatedState(onMade)
    var saving by remember { mutableStateOf(false) }
    var problem by remember(kind, mode) { mutableStateOf<MakerProblem?>(null) }
    val make: (MakerInput) -> Unit = { input ->
        if (!saving) {
            saving = true
            problem = null
            scope.launch {
                val outcome = try {
                    keep(kind, input)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    null
                } finally {
                    saving = false
                }
                when {
                    outcome == null -> problem = MakerProblem.FAILED
                    outcome is MakeOutcome.Kept -> made(MadeSignature(assetId = outcome.record.id, kind = kind))
                    else -> problem = problemOf(outcome)
                }
            }
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        when (mode) {
            SignatureMakerMode.DRAW -> DrawPad(onMake = make, enabled = !saving)
            SignatureMakerMode.TYPE -> TypeTab(kind = kind, onMake = make, enabled = !saving)
        }
        problem?.let { shown ->
            Text(
                text = stringResource(
                    when (shown) {
                        MakerProblem.NO_INK -> SignatureR.string.os_feature_signature_impl_maker_no_ink
                        MakerProblem.UNREADABLE -> SignatureR.string.os_feature_signature_impl_picture_unreadable
                        MakerProblem.FAILED -> SignatureR.string.os_feature_signature_impl_maker_failed
                    },
                ),
                style = AppType.metadata,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
