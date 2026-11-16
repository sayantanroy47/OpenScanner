// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Page
import app.openscanner.core.model.Quad
import app.openscanner.core.ui.PageThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The aspect a page is drawn at when its size is not known yet: a letter-sized page, which most scans are. */
private const val UNKNOWN_ASPECT = 0.75f

/**
 * The "Check the crops" screen (G-004): every page of the document with its edges drawn over its original, on one screen, so a
 * batch can be checked at a glance rather than page by page. A tap on a page opens it for adjusting. "Auto-crop again" finds the
 * edges again for every page the person has not set by hand; a page set by hand keeps its crop.
 *
 * [found] is how many pages the last "Auto-crop again" set, or null before it has run. While [running], its button says it is finding the
 * edges and cannot be pressed again, and the count of a run before it is not shown (R02-013).
 */
@Composable
internal fun CropCheckScreen(
    pages: List<Page>,
    found: Int?,
    onPick: (Int) -> Unit,
    onAutoCrop: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    running: Boolean = false,
) {
    Column(modifier.fillMaxSize().background(OsTheme.colors.paper).statusBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_back),
                onClick = onClose,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.os_feature_editor_impl_check_crops_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = stringResource(R.string.os_feature_editor_impl_check_crops_hint),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = CELL_MIN_WIDTH),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(pages, key = { _, page -> page.id.value }) { index, page ->
                CropCell(page = page, number = index + 1, onClick = { onPick(index) })
            }
        }

        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            found?.takeUnless { running }?.let {
                Text(
                    text = if (it == 0) {
                        stringResource(R.string.os_feature_editor_impl_check_crops_none)
                    } else {
                        pluralStringResource(R.plurals.os_feature_editor_impl_check_crops_found, it, it)
                    },
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            OsPrimaryButton(
                text = stringResource(
                    if (running) {
                        R.string.os_feature_editor_impl_check_crops_running
                    } else {
                        R.string.os_feature_editor_impl_check_crops_auto_all
                    },
                ),
                onClick = onAutoCrop,
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.os_feature_editor_impl_check_crops_auto_all_hint),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** One page in the grid: its original with the crop drawn over it, and whether the person set the crop by hand. */
@Composable
private fun CropCell(page: Page, number: Int, onClick: () -> Unit) {
    val byHand = page.recipe.quad != page.recipe.capturedQuad
    val state = stringResource(
        if (byHand) R.string.os_feature_editor_impl_check_crops_by_hand else R.string.os_feature_editor_impl_check_crops_automatic,
    )
    val label = stringResource(R.string.os_feature_editor_impl_check_crops_cd_page, number, state)
    val quad = page.recipe.quad ?: Quad.FULL
    // The original's shape, which the crop is a fraction of; the page's stored size is its render's.
    val aspect by produceState(UNKNOWN_ASPECT, page.originalPath) {
        value = withContext(Dispatchers.IO) { UprightBitmap.sizeOf(page.originalPath) }
            ?.let { (width, height) -> width.toFloat() / height } ?: UNKNOWN_ASPECT
    }
    val edge = OsTheme.colors.accent
    Column(
        Modifier
            .semantics { contentDescription = label }
            .clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .background(OsTheme.colors.outline),
        ) {
            PageThumbnail(
                path = page.originalPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                background = Color.Transparent,
            )
            Canvas(Modifier.fillMaxSize()) {
                val corners = quad.points
                if (corners.isEmpty()) return@Canvas
                val outline = Path().apply {
                    moveTo(corners.first().x * size.width, corners.first().y * size.height)
                    corners.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
                    close()
                }
                drawPath(path = outline, color = edge, style = Stroke(width = EDGE_WIDTH.toPx()))
            }
        }
        Text(
            text = stringResource(R.string.os_feature_editor_impl_check_crops_cell, number),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            text = state,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private val CELL_MIN_WIDTH = 150.dp
private val EDGE_WIDTH = 2.dp
