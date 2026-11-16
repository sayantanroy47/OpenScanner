// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.model.Quad
import app.openscanner.core.ui.crop.CropEditorSurface

/**
 * The shot just taken, on its crop (FR-CAP-004): the camera's outline over the whole picture, with every corner and side
 * draggable, and the page kept or taken again from here. The camera waits while this is shown.
 *
 * The outline the camera found stays as the snapping target, so a corner dragged near it lands back on it. "Whole
 * picture" is there for a page the camera could not find at all: the crop then starts from the frame's edges.
 *
 * Back keeps the shot as it is cropped (A1-014): a stray back gesture must never throw a page away, and Retake stays the one
 * deliberate press that does. When the outline check doubted the outline ([CropCheck.doubtful]) a line under the title says
 * so, because the check then opened without being asked for.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CropCheckOverlay(
    check: CropCheck,
    onKeep: (Quad) -> Unit,
    onRetake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Keyed on the page: a second shot starts from its own outline, not from the corners the last one was left with.
    var quad by remember(check.pageId) { mutableStateOf(check.quad) }
    BackHandler(onBack = { onKeep(quad) })
    Column(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.os_feature_camera_impl_crop_check_title),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { heading() },
        )
        if (check.doubtful) {
            Text(
                text = stringResource(R.string.os_feature_camera_impl_crop_check_doubtful),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            CropEditorSurface(
                imagePath = check.imagePath,
                quad = quad,
                onQuadChange = { quad = it },
                detectedQuad = check.quad.takeIf { it != Quad.FULL },
            )
        }
        // The actions wrap onto a further line when a large font leaves no room for all of them, so Keep, the primary action,
        // is always fully on screen. When they fit, the look is as before: the two text actions on the left, Keep at the right.
        val whole = quad == Quad.FULL
        FlowRow(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.heightIn(min = ACTION_MIN_HEIGHT), contentAlignment = Alignment.Center) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_camera_impl_crop_check_retake),
                        onClick = onRetake,
                        color = Color.White,
                    )
                }
                Box(Modifier.heightIn(min = ACTION_MIN_HEIGHT), contentAlignment = Alignment.Center) {
                    OsTextButton(
                        text = stringResource(
                            if (whole) {
                                R.string.os_feature_camera_impl_crop_check_found
                            } else {
                                R.string.os_feature_camera_impl_crop_check_whole
                            },
                        ),
                        onClick = { quad = if (whole) check.quad else Quad.FULL },
                        enabled = !(whole && check.quad == Quad.FULL),
                        color = Color.White,
                    )
                }
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_camera_impl_crop_check_keep),
                onClick = { onKeep(quad) },
                modifier = Modifier.heightIn(min = ACTION_MIN_HEIGHT),
            )
        }
    }
}

/** The smallest a crop check action is, so each one is an easy target at any font size. */
private val ACTION_MIN_HEIGHT = 48.dp
