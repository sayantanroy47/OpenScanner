// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The first run's opening frame (Milestone R, R.12, the O2 call): no slides, one empty page outline and one line of guidance.
 *
 * It asks for nothing until "Turn on the camera" is tapped, which is the only prompt the first run shows. "Look around first"
 * opens the empty Library, which offers the same first scan.
 */
@Composable
internal fun FirstRunIntro(
    onTurnOn: () -> Unit,
    onLookAround: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(OsTheme.colors.background),
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_look_around),
            onClick = onLookAround,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp),
        )
        Column(
            Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The empty page the first scan will fill: a page outline, drawn in the rim colour until there is a picture.
            Box(
                Modifier
                    .fillMaxWidth(OUTLINE_WIDTH_FRACTION)
                    .aspectRatio(A4_ASPECT)
                    .border(1.dp, OsTheme.colors.rim, RoundedCornerShape(OsTheme.shape.card)),
            )
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.os_feature_camera_impl_first_guidance),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.os_feature_camera_impl_first_why),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_camera_impl_turn_on_camera),
            onClick = onTurnOn,
            icon = OsIcons.Camera,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(24.dp)
                .fillMaxWidth(),
        )
    }
}

private const val OUTLINE_WIDTH_FRACTION = 0.6f
