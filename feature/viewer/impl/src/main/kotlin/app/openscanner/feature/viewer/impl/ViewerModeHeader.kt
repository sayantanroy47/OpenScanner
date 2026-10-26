// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsProgressCard
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.feature.viewer.impl.R as ViewerR

/** The viewer's modes that own the pages and the header while they are on (R.14d2). */
enum class ViewerMode {
    ANNOTATE,
    FILL_SIGN,
}

/** The mode on now, or null while the viewer reads. Annotate wins when both are somehow on, as it owns the pages first. */
fun modeOf(state: PdfViewerState): ViewerMode? = when {
    state.annotate.active -> ViewerMode.ANNOTATE
    state.fill.active -> ViewerMode.FILL_SIGN
    else -> null
}

/**
 * The one header of a viewer mode (R.14d2, X2's shared rules): the back arrow on the start side, the mode's name, and one meta line, the
 * document's title. It replaces the reading bar while the mode is on and does not hide with the chrome, so the way out is always there.
 * There is no trailing close: back is the one way out.
 */
@Composable
internal fun ViewerModeHeader(
    mode: ViewerMode,
    documentTitle: String,
    onBack: () -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(HEADER_INSET),
        shape = HEADER_SHAPE,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(
                    when (mode) {
                        ViewerMode.ANNOTATE -> ViewerR.string.os_feature_viewer_impl_mode_annotate_back
                        ViewerMode.FILL_SIGN -> ViewerR.string.os_feature_viewer_impl_back
                    },
                ),
                onClick = onBack,
            )
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(
                    text = stringResource(
                        when (mode) {
                            ViewerMode.ANNOTATE -> ViewerR.string.os_feature_viewer_impl_annotate_enter
                            ViewerMode.FILL_SIGN -> ViewerR.string.os_feature_viewer_impl_fill_action
                        },
                    ),
                    style = AppType.sheetTitle,
                    color = OsTheme.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = documentTitle.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_untitled) },
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A change annotate mode makes over the whole document, as it runs: what it is doing and how far it has got (R.14d2). */
@Composable
internal fun AnnotateWorkCard(work: AnnotateWork, modifier: Modifier = Modifier) {
    OsProgressCard(
        title = stringResource(
            when (work.kind) {
                AnnotateWorkKind.REMOVING -> ViewerR.string.os_feature_viewer_impl_annotate_work_removing
                AnnotateWorkKind.IMPORTING -> ViewerR.string.os_feature_viewer_impl_annotate_work_importing
            },
        ),
        fraction = work.fraction,
        count = when (work.kind) {
            AnnotateWorkKind.REMOVING -> osPageOf(work.done, work.total)
            AnnotateWorkKind.IMPORTING -> stringResource(ViewerR.string.os_feature_viewer_impl_annotate_work_count, work.done, work.total)
        },
        canLeave = false,
        modifier = modifier.fillMaxWidth().padding(HEADER_INSET),
    )
}

private val HEADER_SHAPE = RoundedCornerShape(28.dp)
private val HEADER_INSET = 12.dp
