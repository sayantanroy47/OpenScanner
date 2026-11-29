// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.pdf.viewer.PdfActiveContent
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfInspectionJson
import app.openscanner.engine.pdf.viewer.PdfLayer
import app.openscanner.engine.pdf.viewer.PdfPageUsage
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.reflow.ReflowBlock
import app.openscanner.engine.pdf.viewer.reflow.ReflowKind
import app.openscanner.engine.pdf.viewer.tables.PdfTable
import app.openscanner.engine.pdf.viewer.tables.TableExport
import app.openscanner.feature.viewer.api.AndroidSpeaker
import app.openscanner.feature.viewer.api.ReadAloudController
import app.openscanner.feature.viewer.api.ReadAloudStatus
import app.openscanner.feature.viewer.api.ReadAloudUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.min
import app.openscanner.feature.viewer.impl.R as ViewerR

/** The tools the viewer offers from its tools sheet (M4 phase 4.4). */
enum class ViewerProTool {
    REFLOW,
    TABLES,
    LAYERS,
    ATTACHMENTS,
    INSPECTOR,
    SEARCH,
    TRIM,
}

/**
 * The viewer's tools over one open PDF: the active-content banner, the tools button, the tools sheet, and the table selection
 * drawn over the pages. It sits over the viewer and reads the viewer's state; its own reads go through [ViewerToolsViewModel].
 */
@Composable
internal fun ViewerProHost(
    documentId: DocumentId,
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    /** The password the viewer opened the file with, so the tools open it too (null for a file with none). */
    openPassword: String? = null,
) {
    if (state.loading || state.failure != null) return
    val tools = osAssistedViewModel<ViewerToolsViewModel>(
        extras = toolsExtras(documentId),
        key = "pdf-tools-${documentId.value}",
    )
    LaunchedEffect(openPassword) { tools.useOpenPassword(openPassword) }
    val ui by tools.state.collectAsStateWithLifecycle()
    // The open tool lives in the viewer's state, so the page layers can be suspended while it is open (M4 4.4, M3 3.4).
    val open = state.proTool
    // Back closes the open tool before it leaves the screen; a table selection goes with it, as the tool's close button does.
    BackHandler(enabled = open != null) {
        if (open == ViewerProTool.TABLES) tools.clearTable()
        onAction(PdfViewerAction.OpenProTool(null))
    }
    val content = ui.inspection?.activeContent
    // The reflow text and the page usage are read when the tool that shows them opens, not every time a document is opened.
    LaunchedEffect(open) {
        // The tools' copy of the file is opened while a tool sheet is open, and let go when it closes: nothing keeps a second parse of
        // the document for a viewer that no tool is used on.
        if (open == null) tools.toolClosed() else tools.toolOpened()
        when (open) {
            ViewerProTool.REFLOW -> tools.loadReflow()
            ViewerProTool.INSPECTOR -> tools.loadPageUsage()
            else -> Unit
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // The banner tells, once; then it gets out of the way. Shown for good it covered the top of the first page, a form's first
        // fields among it, and nothing closed it.
        // Not keyed on the inspection, which is read again and again: the document's tools model keeps the close, so it also stays closed
        // when this layer leaves composition and comes back (D3-010).
        val bannerClosed by tools.activeContentNoticeClosed.collectAsStateWithLifecycle()
        if (content != null && content.hasAny && !bannerClosed) {
            ActiveContentBanner(
                content = content,
                safeMode = state.safeMode,
                onSafeMode = { onAction(PdfViewerAction.SafeMode(it)) },
                onClose = { tools.closeActiveContentNotice() },
                glass = glass,
                // Clear of the reading tools' button at the top end, which sat on the banner's first line.
                modifier = Modifier.align(Alignment.TopCenter).padding(start = GUTTER, end = GUTTER + TOOLS_BUTTON, top = BANNER_TOP),
            )
        }
        val tool = open
        if (tool == null) {
            // Not the book of the bar's Reading settings: two book buttons on one screen did different things (D3-009).
            // Not while the search bar is open: its second row of options reaches down to this button, which sat on "Ignore accents".
            if (!state.search.open) {
                OsIconButton(
                    icon = OsIcons.Text,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_pro_open_tools),
                    onClick = { onAction(PdfViewerAction.OpenProTool(ViewerProTool.REFLOW)) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = TOOLS_TOP, end = GUTTER),
                )
            }
        } else {
            ToolSheet(
                tool = tool,
                ui = ui,
                state = state,
                tools = tools,
                onSelectTool = { onAction(PdfViewerAction.OpenProTool(it)) },
                onAction = onAction,
                glass = glass,
                onClose = {
                    if (tool == ViewerProTool.TABLES) tools.clearTable()
                    onAction(PdfViewerAction.OpenProTool(null))
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * The table selection layer, drawn over the pages and under the bars (A7d-019): a drag over the pages reads the table under it. It is
 * drawn by the screen before the bars, so the bars take their own taps while the Tables tool is open.
 */
@Composable
internal fun ViewerProTableLayer(documentId: DocumentId, state: PdfViewerState, onAction: (PdfViewerAction) -> Unit) {
    if (state.loading || state.failure != null || state.proTool != ViewerProTool.TABLES) return
    val tools = osAssistedViewModel<ViewerToolsViewModel>(
        extras = toolsExtras(documentId),
        key = "pdf-tools-${documentId.value}",
    )
    TableSelectionOverlay(
        state = state,
        onAction = onAction,
        onSelected = { page, rect -> tools.selectTable(page, rect) },
        modifier = Modifier.fillMaxSize(),
    )
}

private fun toolsExtras(documentId: DocumentId): CreationExtras = MutableCreationExtras().apply {
    set(ViewerToolsViewModel.DOCUMENT_ID, documentId)
}

/** The banner that says what in the file can act, and offers safe mode (FR-VWR-018). */
@Composable
private fun ActiveContentBanner(
    content: PdfActiveContent,
    safeMode: Boolean,
    onSafeMode: (Boolean) -> Unit,
    onClose: () -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val found = listOfNotNull(
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_scripts)
            .takeIf { content.javascript > 0 || content.openActionScript },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_launch).takeIf { content.launch > 0 },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_submit).takeIf { content.submit > 0 },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_programs)
            .takeIf { content.executableAttachments > 0 },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_links).takeIf { content.uri > 0 },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_forms).takeIf { content.hasForms },
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_actions).takeIf { content.additionalActions > 0 },
    )
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = BANNER_SHAPE) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = TOOLS_BUTTON)) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_title),
                style = TITLE_STYLE,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_banner_body, found.joinToString(", ")),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
            OsTextButton(
                text = stringResource(
                    if (safeMode) {
                        ViewerR.string.os_feature_viewer_impl_pro_banner_safe_on
                    } else {
                        ViewerR.string.os_feature_viewer_impl_pro_banner_safe_off
                    },
                ),
                onClick = { onSafeMode(!safeMode) },
            )
        }
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_panel_close),
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

/** The tools sheet: a row of tool chips and the open tool beneath it. */
@Composable
private fun ToolSheet(
    tool: ViewerProTool,
    ui: ViewerToolsUi,
    state: PdfViewerState,
    tools: ViewerToolsViewModel,
    onSelectTool: (ViewerProTool) -> Unit,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().heightIn(max = SHEET_MAX_HEIGHT),
        shape = SHEET_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(toolTitle(tool)),
                    style = TITLE_STYLE,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_pro_close_tools),
                    onClick = onClose,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (choice in ViewerProTool.entries) {
                    OsChip(
                        text = stringResource(toolTitle(choice)),
                        selected = choice == tool,
                        onClick = { onSelectTool(choice) },
                    )
                }
            }
            // The search tool is not inside the scrolling column: its hits are a lazy list that scrolls by itself (A7d-020).
            // A file the tools cannot open says so, in place of a tool that would wait for it for ever (A7a-001).
            if (ui.failure != null) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tool_failed),
                    style = BODY_STYLE,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 12.dp),
                )
                return@Column
            }
            if (tool == ViewerProTool.SEARCH) SearchTool(ui = ui, tools = tools, onAction = onAction)
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                when (tool) {
                    ViewerProTool.REFLOW -> ReflowTool(ui = ui, tools = tools)

                    ViewerProTool.TABLES -> TablesTool(
                        ui = ui,
                        tools = tools,
                        onReadPage = {
                            val page = state.currentPage
                            // The whole page, or its content box while trim margins are on: the same region a drag over the drawn page covers.
                            state.sizes[page]?.let { size ->
                                tools.selectTable(page, state.cropOf(page) ?: PdfRect(0f, 0f, size.width, size.height))
                            }
                        },
                    )

                    ViewerProTool.LAYERS -> LayersTool(layers = state.layers, onAction = onAction)

                    ViewerProTool.ATTACHMENTS -> AttachmentsTool(
                        ui = ui,
                        tools = tools,
                        onChanged = { onAction(PdfViewerAction.DocumentChanged) },
                    )

                    ViewerProTool.INSPECTOR -> InspectorTool(ui = ui, documentTitle = state.title)

                    ViewerProTool.SEARCH -> Unit

                    ViewerProTool.TRIM -> TrimTool(trim = state.trimMargins, onAction = onAction)
                }
            }
        }
    }
}

private fun toolTitle(tool: ViewerProTool): Int = when (tool) {
    ViewerProTool.REFLOW -> ViewerR.string.os_feature_viewer_impl_pro_tool_reflow
    ViewerProTool.TABLES -> ViewerR.string.os_feature_viewer_impl_pro_tool_tables
    ViewerProTool.LAYERS -> ViewerR.string.os_feature_viewer_impl_pro_tool_layers
    ViewerProTool.ATTACHMENTS -> ViewerR.string.os_feature_viewer_impl_pro_tool_attachments
    ViewerProTool.INSPECTOR -> ViewerR.string.os_feature_viewer_impl_pro_tool_inspector
    ViewerProTool.SEARCH -> ViewerR.string.os_feature_viewer_impl_pro_tool_search
    ViewerProTool.TRIM -> ViewerR.string.os_feature_viewer_impl_pro_tool_trim
}

/** Reading mode: the reflow text, sized and spaced by the person, with read aloud highlighting the word being spoken. */
@Composable
private fun ReflowTool(ui: ViewerToolsUi, tools: ViewerToolsViewModel) {
    if (ui.reflow.isEmpty()) {
        Text(
            text = stringResource(
                if (ui.reflowReady) {
                    ViewerR.string.os_feature_viewer_impl_pro_reflow_empty
                } else {
                    ViewerR.string.os_feature_viewer_impl_pro_reflow_loading
                },
            ),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        return
    }
    val context = LocalContext.current
    val speech = remember(ui.reflowReady) {
        if (ui.reflowReady) ReadAloudController(AndroidSpeaker(context.applicationContext), ui.reflow.map { it.text }) else null
    }
    DisposableEffect(speech) {
        onDispose { speech?.close() }
    }
    val idle = remember { MutableStateFlow(ReadAloudUi()) }
    val speaking by (speech?.state ?: idle).collectAsStateWithLifecycle()
    val reflowList = rememberLazyListState()
    ReadAloudBar(speech = speech, speaking = speaking, reflowList = reflowList)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_reflow_larger),
            onClick = { tools.setReflowTextScale(ui.reflowTextScale + STEP) },
        )
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_reflow_smaller),
            onClick = { tools.setReflowTextScale(ui.reflowTextScale - STEP) },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_reflow_more_space),
            onClick = { tools.setReflowLineSpacing(ui.reflowLineSpacing + STEP) },
        )
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_reflow_less_space),
            onClick = { tools.setReflowLineSpacing(ui.reflowLineSpacing - STEP) },
        )
    }
    LazyColumn(state = reflowList, modifier = Modifier.fillMaxWidth().heightIn(max = REFLOW_MAX_HEIGHT)) {
        itemsIndexed(ui.reflow) { index, block ->
            ReflowParagraph(
                block = block,
                textScale = ui.reflowTextScale,
                lineSpacing = ui.reflowLineSpacing,
                speaking = speaking.takeIf { it.block == index && it.start >= 0 },
            )
        }
    }
}

@Composable
private fun ReflowParagraph(
    block: ReflowBlock,
    textScale: Float,
    lineSpacing: Float,
    speaking: ReadAloudUi?,
) {
    val isHeading = block.kind == ReflowKind.HEADING
    val size = (if (isHeading) HEADING_SIZE_SP else BODY_SIZE_SP) * textScale
    Text(
        text = if (speaking == null) {
            AnnotatedString(block.text)
        } else {
            highlighted(block.text, speaking.start, speaking.end, OsTheme.colors.accent, emphasis = AppType.sheetTitle)
        },
        // The reader's own size and spacing, on the design system's face and weights (a heading as a sheet title, prose as body).
        style = (if (isHeading) AppType.sheetTitle else AppType.sheetBody).copy(
            fontSize = size.sp,
            lineHeight = (size * lineSpacing).sp,
        ),
        color = OsTheme.colors.ink,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    )
}

/** The reflow text with the span being spoken marked. Offsets are into the block's text, as the controller reports them. */
private fun highlighted(text: String, start: Int, end: Int, mark: Color, emphasis: TextStyle): AnnotatedString {
    val from = start.coerceIn(0, text.length)
    val to = end.coerceIn(from, text.length)
    return buildAnnotatedString {
        append(text.substring(0, from))
        pushStyle(SpanStyle(background = mark.copy(alpha = HIGHLIGHT_ALPHA), fontWeight = emphasis.fontWeight))
        append(text.substring(from, to))
        pop()
        append(text.substring(to))
    }
}

/** Play, pause, resume, stop, speed and voice for read aloud. */
@Composable
private fun ReadAloudBar(speech: ReadAloudController?, speaking: ReadAloudUi, reflowList: LazyListState) {
    Column(modifier = Modifier.fillMaxWidth()) {
        OsSectionHeader(text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_aloud))
        // With no speech engine, the reason is all there is: Play, Stop, speed and voice did nothing and looked usable (D3-005).
        if (speaking.status == ReadAloudStatus.UNAVAILABLE) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_unavailable),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
            return@Column
        }
        // The controls do nothing until the text is read and the speech engine is ready, so they are off until then, not on and silent.
        val ready = speech != null
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (speaking.status) {
                ReadAloudStatus.SPEAKING -> OsSecondaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_pause),
                    onClick = { speech?.pause() },
                    enabled = ready,
                )

                ReadAloudStatus.PAUSED -> OsSecondaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_resume),
                    onClick = { speech?.resume() },
                    enabled = ready,
                )

                else -> OsSecondaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_play),
                    // The reflow items are one per block, in the same order, so the first visible item is the block the
                    // person is reading. Starting there, not at the top, keeps read aloud where the eye is.
                    onClick = { speech?.play(fromBlock = reflowList.firstVisibleItemIndex) },
                    enabled = ready,
                )
            }
            OsSecondaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_stop),
                onClick = { speech?.stop() },
                enabled = ready,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (rate in SPEEDS) {
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_speed_value, rate.toString()),
                    selected = speaking.rate == rate,
                    onClick = { speech?.setRate(rate) },
                    enabled = ready,
                )
            }
        }
        if (speaking.voices.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_read_default_voice),
                    selected = speaking.voice == null,
                    onClick = { speech?.setVoice(null) },
                    enabled = ready,
                )
                for (voice in speaking.voices.take(VOICE_CHOICES)) {
                    OsChip(
                        text = voice,
                        selected = speaking.voice == voice,
                        onClick = { speech?.setVoice(voice) },
                        enabled = ready,
                    )
                }
            }
        }
    }
}

/** Table selection: the rectangle the person drags over the pages, read into a table, and saved as CSV or XLSX (FR-VWR-015). */
@Composable
private fun TablesTool(ui: ViewerToolsUi, tools: ViewerToolsViewModel, onReadPage: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val table = ui.table
    var saveFailed by remember { mutableStateOf(false) }
    val csvSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CSV)) { uri: Uri? ->
        val chosen = table
        if (uri != null && chosen != null) {
            scope.launch {
                saveFailed = !writeTo(context.contentResolver, uri) { TableExport.csv(chosen) }
            }
        }
    }
    val xlsxSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XLSX)) { uri: Uri? ->
        val chosen = table
        if (uri != null && chosen != null) {
            scope.launch {
                saveFailed = !writeTo(context.contentResolver, uri) { TableExport.xlsx(chosen) }
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_hint),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        // The same reading as a drag over the page, for a screen reader or anyone who cannot drag: the whole page is the selection.
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_read_page),
            onClick = onReadPage,
            enabled = !ui.tableReading,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        when {
            ui.tableReading -> Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_reading),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )

            ui.tableFailed -> Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_failed),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )

            table == null -> Unit

            table.isEmpty -> Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_empty),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )

            else -> TableSummary(
                table = table,
                page = ui.tablePage,
                onCsv = { csvSaver.launch(TABLE_CSV) },
                onXlsx = { xlsxSaver.launch(TABLE_XLSX) },
            )
        }
        if (saveFailed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_export_failed),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        OsTextButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_clear),
            onClick = { tools.clearTable() },
        )
    }
}

@Composable
private fun TableSummary(table: PdfTable, page: Int, onCsv: () -> Unit, onXlsx: () -> Unit) {
    Text(
        text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_selection, page + 1),
        style = BODY_STYLE,
        color = OsTheme.colors.inkMuted,
    )
    Text(
        text = stringResource(
            ViewerR.string.os_feature_viewer_impl_pro_tables_size,
            pluralStringResource(ViewerR.plurals.os_feature_viewer_impl_pro_tables_rows, table.rows.size, table.rows.size),
            pluralStringResource(ViewerR.plurals.os_feature_viewer_impl_pro_tables_columns, table.columnCount, table.columnCount),
        ),
        style = BODY_STYLE,
        color = OsTheme.colors.ink,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_csv), onClick = onCsv)
        OsSecondaryButton(text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_xlsx), onClick = onXlsx)
    }
}

/** Layers: each optional content group, shown or hidden (FR-VWR-013). */
@Composable
private fun LayersTool(layers: List<PdfLayer>, onAction: (PdfViewerAction) -> Unit) {
    if (layers.isEmpty()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_layers_empty),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_layers_hint),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        for (layer in layers) {
            OsSwitchRow(
                title = layer.name.ifBlank { "#${layer.index + 1}" },
                subtitle = stringResource(
                    if (layer.visible) {
                        ViewerR.string.os_feature_viewer_impl_pro_layers_visible
                    } else {
                        ViewerR.string.os_feature_viewer_impl_pro_layers_hidden
                    },
                ),
                checked = layer.visible,
                onCheckedChange = { onAction(PdfViewerAction.LayerVisible(layer.index, it)) },
            )
        }
    }
}

/**
 * Attachments: each embedded file, with its type and size, saved through the system's file picker (FR-VWR-014). A file can be
 * added from the picker, or removed. Either edit writes a new version of the document; the list is read again after it.
 */
@Composable
private fun AttachmentsTool(ui: ViewerToolsUi, tools: ViewerToolsViewModel, onChanged: () -> Unit) {
    val attachments = ui.attachments
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<PdfAttachment?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    var addFailed by remember { mutableStateOf(false) }
    var addTooLarge by remember { mutableStateOf(false) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(OCTET_STREAM)) { uri: Uri? ->
        val chosen = pending
        pending = null
        if (uri != null && chosen != null) {
            scope.launch {
                val bytes = tools.attachmentBytes(chosen.index)
                saveFailed = bytes == null || !writeTo(context.contentResolver, uri) { bytes }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                // The file is read on the IO dispatcher: a large attachment would otherwise stall the screen while it is read.
                val picked = withContext(Dispatchers.IO) { readAttachment(context.contentResolver, uri) }
                // A file the provider would not give up, or one too large to attach (A7a-D02), is said so; nothing was added.
                addFailed = picked == PickedFile.Failed
                addTooLarge = picked == PickedFile.TooLarge
                if (picked is PickedFile.Read && tools.editAttachments(listOf(picked.file), emptySet())) onChanged()
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        if (ui.editing) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_editing),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        if (ui.editFailed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_failed_edit),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        if (saveFailed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_save_failed),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        if (addFailed) {
            // The picked file could not be read: nothing was changed, so the text does not say that a change failed to save.
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_failed),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        if (addTooLarge) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_too_large),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_add),
            onClick = { picker.launch(arrayOf("*/*")) },
        )
        if (attachments.isEmpty()) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_empty),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
        for (file in attachments) {
            val size = file.size?.let { formatBytes(it) }
                ?: stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_unknown_size)
            // TalkBack names the attachment, since every row's buttons read "Save" and "Remove" otherwise (A7d-022).
            val saveName = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_save_named, file.name)
            val removeName = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_remove_named, file.name)
            OsListRow(
                title = file.name,
                subtitle = "${file.mimeType} · $size",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OsTextButton(
                            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_save),
                            onClick = {
                                pending = file
                                saver.launch(file.name)
                            },
                            modifier = Modifier.semantics { contentDescription = saveName },
                        )
                        OsTextButton(
                            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_remove),
                            onClick = {
                                scope.launch {
                                    if (tools.editAttachments(emptyList(), setOf(file.index))) onChanged()
                                }
                            },
                            enabled = !ui.editing,
                            modifier = Modifier.semantics { contentDescription = removeName },
                        )
                    }
                },
            )
            if (file.name.substringAfterLast('.', "").lowercase() in PdfActiveContent.EXECUTABLE_EXTENSIONS) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_attachments_executable),
                    style = BODY_STYLE,
                    color = OsTheme.colors.inkMuted,
                )
            }
        }
    }
}

/**
 * Writes the bytes [make] builds to the file the person chose, on the IO dispatcher so a large file does not stall the
 * screen. False when the provider would not open the file or the write failed, so the caller can say so instead of
 * reporting a save that did not happen.
 */
private suspend fun writeTo(resolver: android.content.ContentResolver, uri: Uri, make: () -> ByteArray): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val out = resolver.openOutputStream(uri) ?: return@withContext false
            out.use { it.write(make()) }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A provider that refuses the file, or a writer that fails on the content, is a save that did not happen: the screen says so,
            // rather than the failure ending the screen (the writer's own errors are not all IOExceptions).
            false
        }
    }

/** The largest file that can be attached: it is held whole in memory while it is written into the document (A7a-D02). */
internal const val MAX_ATTACHMENT_BYTES: Long = 100L * 1024 * 1024

/** What the picker gave: the file, a file that is too large, or one the provider would not give up (A7a-D02). */
internal sealed interface PickedFile {
    data class Read(val file: NewAttachment) : PickedFile

    data object TooLarge : PickedFile

    data object Failed : PickedFile
}

/**
 * The file the person picked, as an attachment. A file over [MAX_ATTACHMENT_BYTES] is refused before it is read when the provider says
 * its size, and while it is read otherwise, so a large file is not read to the end. A provider that will not give the bytes, or a file
 * that has gone, is a failure to say, not an exception that ends the screen.
 */
private fun readAttachment(resolver: android.content.ContentResolver, uri: Uri): PickedFile {
    return try {
        if ((declaredSize(resolver, uri) ?: 0L) > MAX_ATTACHMENT_BYTES) return PickedFile.TooLarge
        val stream = resolver.openInputStream(uri) ?: return PickedFile.Failed
        val bytes = stream.use { readCapped(it, MAX_ATTACHMENT_BYTES) } ?: return PickedFile.TooLarge
        PickedFile.Read(NewAttachment(displayName(resolver, uri), resolver.getType(uri) ?: OCTET_STREAM, bytes))
    } catch (failed: IOException) {
        PickedFile.Failed
    } catch (refused: SecurityException) {
        PickedFile.Failed
    } catch (memory: OutOfMemoryError) {
        // The heap could not hold the file beside the rest of the app. That is not a file over the limit, so it is said as a read failure.
        PickedFile.Failed
    }
}

/** The size the provider gives for [uri], or null when it does not give one. */
private fun declaredSize(resolver: android.content.ContentResolver, uri: Uri): Long? =
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it >= 0L } else null
    }

/**
 * The bytes of [input] read in chunks, or null as soon as they pass [limit]: a file of unknown size is refused part way through, not
 * read to its end. Exactly [limit] bytes is allowed.
 */
internal fun readCapped(input: InputStream, limit: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(COPY_CHUNK_BYTES)
    while (true) {
        val read = input.read(chunk)
        if (read < 0) break
        if (out.size().toLong() + read > limit) return null
        out.write(chunk, 0, read)
    }
    return out.toByteArray()
}

private const val COPY_CHUNK_BYTES = 64 * 1024

/** The file's name as the picker shows it, or a plain name when the provider does not give one. */
private fun displayName(resolver: android.content.ContentResolver, uri: Uri): String {
    val fromProvider = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
    return fromProvider?.takeIf { it.isNotBlank() } ?: "attachment"
}

/** The inspector: the file's facts, one line each, what each page uses, and the report exported as JSON (FR-VWR-017). */
@Composable
private fun InspectorTool(ui: ViewerToolsUi, documentTitle: String) {
    val inspection = ui.inspection
    if (inspection == null) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_loading),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saveFailed by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON)) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                saveFailed = !writeTo(context.contentResolver, uri) {
                    PdfInspectionJson.write(inspection, fileName = documentTitle.ifBlank { null }).toByteArray(Charsets.UTF_8)
                }
            }
        }
    }
    val none = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_none)
    val rows = listOf(
        ViewerR.string.os_feature_viewer_impl_pro_inspector_version to inspection.version,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_encryption to inspection.encryption,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_producer to inspection.producer,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_creator to inspection.creator,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_title to inspection.title,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_author to inspection.author,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_created to inspection.creationDate,
        ViewerR.string.os_feature_viewer_impl_pro_inspector_modified to inspection.modDate,
    )
    val standards = buildList {
        if (inspection.conformance.pdfA > 0) {
            add(stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_pdf_a, inspection.conformance.pdfA))
        }
        if (inspection.conformance.pdfUa > 0) {
            add(stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_pdf_ua, inspection.conformance.pdfUa))
        }
    }
    val p = inspection.permissions
    val permissions = listOf(
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_print) to p.print,
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_copy) to p.copy,
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_edit) to p.edit,
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_annotate) to p.annotate,
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_forms) to p.fillForms,
        stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permission_assemble) to p.assemble,
    )
    // The words are read here, in composition: the joinToString lambdas below are not composable contexts.
    val allowedWord = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_allowed)
    val refusedWord = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_refused)
    val permissionText = permissions.joinToString(", ") { (name, allowed) -> "$name: " + if (allowed) allowedWord else refusedWord }
    val embeddedWord = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_font_embedded)
    val notEmbeddedWord = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_font_not_embedded)
    val fonts = inspection.fonts.joinToString("\n") { font ->
        "${font.name} (${font.subtype}, ${if (font.embedded) embeddedWord else notEmbeddedWord})"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        for ((label, value) in rows) {
            FactRow(label = stringResource(label), value = value.ifBlank { none })
        }
        FactRow(
            label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_standards),
            value = standards.joinToString(", ").ifBlank { none },
        )
        FactRow(label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_permissions), value = permissionText)
        FactRow(label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_fonts), value = fonts.ifBlank { none })
        FactRow(
            label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_images),
            value = inspection.imageCount.toString(),
        )
        FactRow(
            label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_forms),
            value = inspection.formFieldCount.toString(),
        )
        FactRow(
            label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_files),
            value = inspection.embeddedFileCount.toString(),
        )
        FactRow(
            label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_objects),
            value = inspection.objectCount.toString(),
        )
        PageUsageList(usage = ui.pageUsage, none = none)
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_export),
            onClick = { exporter.launch("${documentTitle.ifBlank { "document" }}-inspection.json") },
        )
        if (saveFailed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_export_failed),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
            )
        }
    }
}

/** What each page uses: its images and the fonts in its resources, page by page (FR-VWR-017). */
@Composable
private fun PageUsageList(usage: List<PdfPageUsage>, none: String) {
    if (usage.isEmpty()) return
    OsSectionHeader(text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_per_page))
    for (page in usage) {
        val fonts = page.fonts.joinToString(", ") { it.name }.ifBlank { none }
        FactRow(
            label = pluralStringResource(
                ViewerR.plurals.os_feature_viewer_impl_pro_inspector_page_row,
                page.images,
                page.page + 1,
                page.images,
            ),
            value = stringResource(ViewerR.string.os_feature_viewer_impl_pro_inspector_page_fonts, fonts),
        )
    }
}

@Composable
private fun FactRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(text = label, style = AppType.sectionHeader, color = OsTheme.colors.inkFaint)
        Text(text = value, style = BODY_STYLE, color = OsTheme.colors.ink)
    }
}

/** The regular-expression search over the pages (FR-VWR-016): hits are listed by page, and a tap goes to the page. */
@Composable
private fun ColumnScope.SearchTool(ui: ViewerToolsUi, tools: ViewerToolsViewModel, onAction: (PdfViewerAction) -> Unit) {
    val regex = ui.regex
    OsTextField(
        value = regex.pattern,
        onValueChange = { tools.search(it, regex.caseSensitive, regex.ignoreDiacritics) },
        label = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_hint),
    )
    OsSwitchRow(
        title = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_case),
        checked = regex.caseSensitive,
        onCheckedChange = { tools.search(regex.pattern, it, regex.ignoreDiacritics) },
    )
    OsSwitchRow(
        title = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_diacritics),
        checked = regex.ignoreDiacritics,
        onCheckedChange = { tools.search(regex.pattern, regex.caseSensitive, it) },
    )
    when {
        regex.invalid -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_invalid),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )

        regex.running -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_running),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )

        regex.stopped -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_stopped),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )

        regex.hits.isEmpty() && regex.pattern.isNotBlank() -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_none),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
    }
    // Only the rows on screen are composed; the list takes the room the sheet has left, and scrolls (A7d-020).
    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
        itemsIndexed(regex.hits) { _, hit ->
            OsListRow(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_pro_search_hit, hit.page + 1),
                subtitle = hit.excerpt,
                // A tap goes to the page the hit is on, and the panel closes so the page is what the person sees.
                onClick = {
                    onAction(PdfViewerAction.GoTo(hit.page))
                    onAction(PdfViewerAction.OpenProTool(null))
                },
            )
        }
    }
}

/**
 * Trim margins (FR-VWR-012): a switch for the continuous viewer. On, every page is laid out and drawn at its content box; the
 * file is not changed, and the choice is remembered with the document's view.
 */
@Composable
private fun TrimTool(trim: Boolean, onAction: (PdfViewerAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_pro_trim_hint),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )
        OsSwitchRow(
            title = stringResource(ViewerR.string.os_feature_viewer_impl_pro_trim_switch),
            checked = trim,
            onCheckedChange = { onAction(PdfViewerAction.TrimMargins(it)) },
        )
    }
}

/**
 * Drags a rectangle over the pages and reports it as the page it starts on and its box in points (FR-VWR-015). A drag that runs
 * past the page it started on is cut at that page's edge, so a table is read from one page at a time.
 *
 * The selection starts on a long press. This layer sits over the pages, so it takes every touch itself: a press that moves
 * before the long press time is handed to the pages as a pan (and fling), so a one-finger drag still scrolls the document.
 */
@Composable
private fun TableSelectionOverlay(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    onSelected: (Int, PdfRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    var start by remember { mutableStateOf<Offset?>(null) }
    var end by remember { mutableStateOf<Offset?>(null) }
    val latest by rememberUpdatedState(state)
    val latestAction by rememberUpdatedState(onAction)
    val scope = rememberCoroutineScope()
    val fling = remember { FlingState() }
    val accent = OsTheme.colors.accent
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_pro_tables_hint)
    Canvas(
        modifier = modifier
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Held still for the long press time is a selection. Moved first is a pan.
                    // Lifted first is a tap, which the tool does not act on.
                    val movedFirst = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        liftsOrDrifts(down.id, down.position, viewConfiguration.touchSlop)
                    }
                    if (movedFirst == true) {
                        panPages(fling, scope, latestAction)
                    } else if (movedFirst == null) {
                        start = down.position
                        end = down.position
                        followUntilLift(down.id) { end = it }
                        val a = start
                        val b = end
                        start = null
                        end = null
                        if (a != null && b != null) {
                            selectionOf(latest, a, b)?.let { (page, rect) -> onSelected(page, rect) }
                        }
                    }
                }
            },
    ) {
        val a = start ?: return@Canvas
        val b = end ?: return@Canvas
        drawRect(
            color = accent.copy(alpha = SELECTION_ALPHA),
            topLeft = Offset(min(a.x, b.x), min(a.y, b.y)),
            size = Size(abs(a.x - b.x), abs(a.y - b.y)),
        )
    }
}

/** Waits until the pointer lifts (false) or moves more than [slop] from [origin] (true). The movement is left for [panPages]. */
private suspend fun AwaitPointerEventScope.liftsOrDrifts(pointer: PointerId, origin: Offset, slop: Float): Boolean {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer } ?: return false
        if (!change.pressed) return false
        if ((change.position - origin).getDistance() > slop) return true
    }
}

/** Follows the pointer until every finger is up, reporting where the first one is, so a selection can be drawn as it goes. */
private suspend fun AwaitPointerEventScope.followUntilLift(pointer: PointerId, onMove: (Offset) -> Unit) {
    var pressed: Boolean
    do {
        val event = awaitPointerEvent()
        event.changes.firstOrNull { it.id == pointer }?.let { onMove(it.position) }
        event.changes.forEach { if (it.positionChanged()) it.consume() }
        pressed = event.changes.any { it.pressed }
    } while (pressed)
}

/**
 * Pans the pages with a drag that began as a plain touch, moving them as the viewer does with no tool open: pinches zoom and the
 * release hands its velocity on as a fling.
 */
private suspend fun AwaitPointerEventScope.panPages(
    fling: FlingState,
    scope: CoroutineScope,
    onAction: (PdfViewerAction) -> Unit,
) {
    fling.stop()
    val tracker = VelocityTracker()
    var pressed: Boolean
    do {
        val event = awaitPointerEvent()
        val zoom = event.calculateZoom()
        val pan = event.calculatePan()
        val centroid = event.calculateCentroid(useCurrent = true)
        if (zoom != 1f) onAction(PdfViewerAction.ZoomBy(zoom, centroid.x, centroid.y))
        // The finger moves the content with it, so the scroll moves the other way.
        if (pan != Offset.Zero) onAction(PdfViewerAction.Moved(dx = -pan.x, dy = -pan.y))
        event.changes.forEach { change ->
            tracker.addPosition(change.uptimeMillis, change.position)
            if (change.positionChanged()) change.consume()
        }
        pressed = event.changes.any { it.pressed }
    } while (pressed)
    val velocity = tracker.calculateVelocity()
    fling.start(scope, Offset(velocity.x, velocity.y)) { delta ->
        onAction(PdfViewerAction.Moved(dx = -delta.x, dy = -delta.y))
    }
}

/** The page a screen-space drag starts on and its box in that page's points, or null when the drag starts off every page. */
internal fun selectionOf(state: PdfViewerState, a: Offset, b: Offset): Pair<Int, PdfRect>? {
    val layout = state.layout ?: return null
    val scale = layout.pixelsPerPoint
    if (scale <= 0f) return null
    val ax = a.x + state.scroll.x
    val ay = a.y + state.scroll.y
    val frame = layout.frameAt(ax, ay) ?: return null
    val left = frame.left
    val top = frame.top
    val right = frame.left + frame.width
    val bottom = frame.top + frame.height
    val x1 = ax.coerceIn(left, right)
    val y1 = ay.coerceIn(top, bottom)
    val x2 = (b.x + state.scroll.x).coerceIn(left, right)
    val y2 = (b.y + state.scroll.y).coerceIn(top, bottom)
    // A trimmed page is laid out from its content box, so the crop's corner is added back: the table is read from the text of the whole
    // page, in the page's own points (as the annotations are, A7b-003), not from the corner of the box that is drawn.
    val crop = state.cropOf(frame.page)
    val originX = crop?.left ?: 0f
    val originY = crop?.top ?: 0f
    val rect = PdfRect(
        left = (min(x1, x2) - left) / scale + originX,
        top = (min(y1, y2) - top) / scale + originY,
        right = (maxOf(x1, x2) - left) / scale + originX,
        bottom = (maxOf(y1, y2) - top) / scale + originY,
    )
    return if (rect.isEmpty) null else frame.page to rect
}

private fun formatBytes(bytes: Long): String = when {
    bytes < KILO -> "$bytes B"
    bytes < KILO * KILO -> "%.1f KB".format(bytes / KILO.toDouble())
    else -> "%.1f MB".format(bytes / (KILO * KILO).toDouble())
}

private const val OCTET_STREAM = "application/octet-stream"
private const val JSON = "application/json"
private const val CSV = "text/csv"
private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
private const val TABLE_CSV = "table.csv"
private const val TABLE_XLSX = "table.xlsx"
private const val KILO = 1024L
private const val STEP = 0.1f
private const val HIGHLIGHT_ALPHA = 0.35f
private const val SELECTION_ALPHA = 0.25f
private const val BODY_SIZE_SP = 15f
private const val HEADING_SIZE_SP = 19f
private const val VOICE_CHOICES = 6
private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f)
private val GUTTER: Dp = 16.dp
private val TOOLS_TOP: Dp = 56.dp

/** The reading tools' button, which the banner leaves room for at its end. */
private val TOOLS_BUTTON: Dp = 48.dp
private val BANNER_TOP: Dp = 64.dp
private val BANNER_SHAPE = RoundedCornerShape(24.dp)
private val SHEET_SHAPE = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val SHEET_MAX_HEIGHT: Dp = 520.dp
private val REFLOW_MAX_HEIGHT: Dp = 260.dp
private val TITLE_STYLE = AppType.sheetTitle
private val BODY_STYLE = AppType.sheetBody.copy(textAlign = TextAlign.Start)
