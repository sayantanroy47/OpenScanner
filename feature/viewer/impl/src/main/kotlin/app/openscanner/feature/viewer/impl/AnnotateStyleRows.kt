// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.feature.viewer.impl.R as ViewerR

/** The tools, and the selected kind, whose line has two ends the person chooses (FR-ANN-007). */
internal fun showsLineEnds(tool: AnnotateTool, selection: AnnotationKind?): Boolean =
    tool == AnnotateTool.LINE || tool == AnnotateTool.ARROW || selection == AnnotationKind.LINE

/** The tools, and the selected kinds, whose border can be drawn dashed (FR-ANN-007). */
internal fun showsDashed(tool: AnnotateTool, selection: AnnotationKind?): Boolean =
    tool in DASHABLE_TOOLS || (selection != null && selection in DASHABLE_KINDS)

/** The line ends the person can choose, in the order the rows show them. */
internal val LINE_ENDINGS: List<PdfLineEnding> = listOf(
    PdfLineEnding.NONE,
    PdfLineEnding.OPEN_ARROW,
    PdfLineEnding.CLOSED_ARROW,
    PdfLineEnding.CIRCLE,
    PdfLineEnding.SQUARE,
    PdfLineEnding.DIAMOND,
)

/** The words a line end is named by. The ends the rows do not offer read as no end. */
internal fun lineEndLabelResource(ending: PdfLineEnding): Int = when (ending) {
    PdfLineEnding.NONE, PdfLineEnding.BUTT, PdfLineEnding.SLASH -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_none
    }

    PdfLineEnding.OPEN_ARROW -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_open_arrow
    }

    PdfLineEnding.CLOSED_ARROW -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_closed_arrow
    }

    PdfLineEnding.CIRCLE -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_circle
    }

    PdfLineEnding.SQUARE -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_square
    }

    PdfLineEnding.DIAMOND -> {
        ViewerR.string.os_feature_viewer_impl_annotate_end_diamond
    }
}

/**
 * The start and the finish of a line (FR-ANN-007): one row of ends for each. The end in use is selected, and a choice sends both ends,
 * so the other one is kept.
 */
@Composable
internal fun AnnotateLineEndRows(
    lineStart: PdfLineEnding,
    lineEnd: PdfLineEnding,
    onAction: (PdfViewerAction) -> Unit,
) {
    LineEndRow(
        label = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_line_start),
        selected = lineStart,
        onChoose = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetLineEnds(it, lineEnd))) },
    )
    LineEndRow(
        label = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_line_finish),
        selected = lineEnd,
        onChoose = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetLineEnds(lineStart, it))) },
    )
}

@Composable
private fun LineEndRow(label: String, selected: PdfLineEnding, onChoose: (PdfLineEnding) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = AppType.pageCounter,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.padding(end = 8.dp),
        )
        LINE_ENDINGS.forEach { ending ->
            OsChip(
                text = stringResource(lineEndLabelResource(ending)),
                selected = ending == selected,
                onClick = { onChoose(ending) },
                modifier = CHIP_MODIFIER,
            )
        }
    }
}

/** The dashed choice for a border (FR-ANN-007): a chip that is chosen while the border is dashed. */
@Composable
internal fun AnnotateDashedChip(dashed: Boolean, onAction: (PdfViewerAction) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_dashed),
            selected = dashed,
            onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetDashed(!dashed))) },
            modifier = CHIP_MODIFIER,
        )
    }
}

private val DASHABLE_TOOLS: Set<AnnotateTool> = setOf(
    AnnotateTool.RECTANGLE,
    AnnotateTool.CLOUD,
    AnnotateTool.ELLIPSE,
    AnnotateTool.LINE,
    AnnotateTool.ARROW,
    AnnotateTool.INK,
    AnnotateTool.POLYLINE,
    AnnotateTool.POLYGON,
)

private val DASHABLE_KINDS: Set<AnnotationKind> = AnnotationKind.entries.filter { it.hasBorder }.toSet()

/** A chip is a touch target of at least 48 dp, though it is drawn as a pill of its own height. */
private val TOUCH_HEIGHT = 48.dp

private val CHIP_MODIFIER = Modifier.heightIn(min = TOUCH_HEIGHT).padding(end = 6.dp)
