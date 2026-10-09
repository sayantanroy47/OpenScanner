// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.theme.OsTheme

/** The camera's mode id for Evidence. */
internal const val EVIDENCE_MODE = "evidence"

/**
 * Asks, once and with the reason, whether Evidence mode may note where the phone is (M1 1.23-02, FR-SEC-007).
 *
 * It does not block the camera: a person who would rather not say where they are taps **Not now** and scans, and the signed
 * record says that no location was available.
 */
@Composable
internal fun EvidenceLocationCard(
    onAllow: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.surfaceRaised)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_camera_impl_evidence_location_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.os_feature_camera_impl_evidence_location_message),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_camera_impl_evidence_location_allow),
                onClick = onAllow,
            )
            OsChip(
                text = stringResource(R.string.os_feature_camera_impl_evidence_location_skip),
                onClick = onSkip,
            )
        }
    }
}
