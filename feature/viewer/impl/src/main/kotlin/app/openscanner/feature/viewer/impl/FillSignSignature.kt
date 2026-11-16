// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.feature.signature.api.SignatureMaker
import app.openscanner.feature.signature.api.SignatureMakerMode
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The signature maker the viewer's entries hand down (R.14d2). Null where no maker is bound (a screenshot, a test): the signature step
 * then offers only the saved signatures, so nothing is shown that cannot work.
 */
internal val LocalSignatureMaker = staticCompositionLocalOf<SignatureMaker?> { null }

/**
 * Fill and sign's signature step (R.6 gap, R.14d2): Draw, Type or Reuse saved, then a tap on the page places it.
 *
 * Draw and Type are the signature feature's own maker, reached through its contract; what is made is kept in the library first, then
 * chosen here (`FillSignAction.SignatureMade`), and the step turns to the saved ones with the new one marked. Reuse saved lists the
 * library's entries of the tool's kind, as the step always did. [onChoose] is what a saved entry does when it is tapped: the tool's own
 * step chooses it for the next tap, a signature field places it at once (G-001).
 */
@Composable
internal fun SignatureStepPanel(
    ui: FillSignUi,
    kind: SignatureKind,
    send: (FillSignAction) -> Unit,
    onChoose: (String) -> Unit = { assetId -> send(FillSignAction.ChoosePicture(assetId)) },
) {
    val maker = LocalSignatureMaker.current
    val steps = SignatureStep.offered(makerAvailable = maker != null)
    var step by remember(kind, maker != null) {
        mutableStateOf(SignatureStep.initial(ui.pictures, kind, makerAvailable = maker != null))
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (steps.size > 1) {
            OsSegmentedControl(
                options = steps,
                selected = step,
                onSelect = { step = it },
                label = { option -> stringResource(stepLabel(option)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        when (step) {
            SignatureStep.DRAW, SignatureStep.TYPE -> maker?.Maker(
                kind = kind,
                mode = if (step == SignatureStep.DRAW) SignatureMakerMode.DRAW else SignatureMakerMode.TYPE,
                onMade = { made ->
                    send(FillSignAction.SignatureMade(made.assetId))
                    step = SignatureStep.SAVED
                },
                modifier = Modifier.fillMaxWidth(),
            )

            SignatureStep.SAVED -> SavedSignatures(ui = ui, kind = kind, canMake = maker != null, onChoose = onChoose)
        }
    }
}

/** The library's entries of [kind], one to choose before the tap that places it. */
@Composable
private fun SavedSignatures(ui: FillSignUi, kind: SignatureKind, canMake: Boolean, onChoose: (String) -> Unit) {
    val choices = ui.pictures.filter { it.kind == kind }
    if (choices.isEmpty()) {
        Text(
            text = stringResource(
                if (canMake) {
                    ViewerR.string.os_feature_viewer_impl_fill_saved_none
                } else {
                    ViewerR.string.os_feature_viewer_impl_fill_no_pictures
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        return
    }
    Text(
        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pick_picture),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (choice in choices) {
            OsChip(
                text = choice.label.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_fill_untitled) },
                selected = ui.chosenPictureId == choice.assetId,
                onClick = { onChoose(choice.assetId) },
                modifier = Modifier.padding(end = 6.dp),
            )
        }
    }
}

private fun stepLabel(step: SignatureStep): Int = when (step) {
    SignatureStep.DRAW -> ViewerR.string.os_feature_viewer_impl_fill_step_draw
    SignatureStep.TYPE -> ViewerR.string.os_feature_viewer_impl_fill_step_type
    SignatureStep.SAVED -> ViewerR.string.os_feature_viewer_impl_fill_step_saved
}
