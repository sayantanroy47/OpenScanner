// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.ui.DoMoreSheet
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfSize
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import app.openscanner.feature.viewer.impl.R as ViewerR

private val BAR_SHAPE = RoundedCornerShape(28.dp)
private val PANEL_SHAPE = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val BAR_INSET = 12.dp

/** The viewer's bars are nearly solid over the page, so the text under them does not show through (DF1-009). */
private const val BAR_TINT_ALPHA = 0.92f
private val ITEM_HEIGHT = 48.dp
private val THUMBNAIL_CELL = 104.dp
private val THUMBNAIL_IMAGE = 88.dp

/** The top bar: back, the title, and the search, outline and pages buttons; it becomes the search field while searching. */
@Composable
fun ChromeTop(
    state: PdfViewerState,
    onBack: () -> Unit,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
    /**
     * The "Do more" offer for the document (R.fixB2): the page tools, ranked as the document screen ranks them. The overflow button
     * opens the sheet and appears only when the offer has a tool in it.
     */
    doMore: DoMoreOffer? = null,
    /** Opens the screen a page tool goes to. */
    onOpenTool: (NavKey) -> Unit = {},
    /** Opens All tools for the document, from the sheet's "All tools" row. */
    onAllTools: () -> Unit = {},
) {
    var doMoreOpen by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = state.chromeVisible,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
        modifier = modifier,
    ) {
        if (state.search.open) {
            SearchBar(state = state, onAction = onAction, glass = glass)
        } else {
            GlassSurface(
                state = glass,
                modifier = Modifier.fillMaxWidth().padding(BAR_INSET),
                shape = BAR_SHAPE,
                colorOverride = OsTheme.colors.paper,
                minTintAlpha = BAR_TINT_ALPHA,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OsIconButton(
                        icon = OsIcons.Back,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_back),
                        onClick = onBack,
                    )
                    // The name steps down before it is cut: four icons left "two-pa..." of "two-pages" at phone width (D3-012).
                    BasicText(
                        text = state.title.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_untitled) },
                        style = TITLE_STYLE.copy(color = OsTheme.colors.ink),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = TITLE_MIN_SIZE,
                            maxFontSize = TITLE_STYLE.fontSize,
                            stepSize = 1.sp,
                        ),
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    OsIconButton(
                        icon = OsIcons.Search,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_search),
                        onClick = { onAction(PdfViewerAction.Search(open = true)) },
                    )
                    if (state.outline?.isNotEmpty() == true) {
                        OsIconButton(
                            icon = OsIcons.Outline,
                            contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_outline),
                            onClick = { onAction(PdfViewerAction.ShowPanel(ViewerPanel.OUTLINE)) },
                        )
                    }
                    OsIconButton(
                        icon = OsIcons.Pages,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_pages),
                        onClick = { onAction(PdfViewerAction.ShowPanel(ViewerPanel.THUMBNAILS)) },
                    )
                    OsIconButton(
                        icon = OsIcons.Book,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_reading),
                        onClick = { onAction(PdfViewerAction.ShowPanel(ViewerPanel.READING)) },
                    )
                    // A file another app shared is read in place; it joins the library only when the person asks (FR-VWR-008).
                    if (state.external) {
                        if (state.addedToLibrary) {
                            OsIconButton(
                                icon = OsIcons.Check,
                                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_added_to_library),
                                enabled = false,
                                onClick = {},
                            )
                        } else {
                            OsIconButton(
                                icon = OsIcons.Download,
                                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_add_to_library),
                                onClick = { onAction(PdfViewerAction.AddToLibrary) },
                            )
                        }
                    }
                    if (doMore != null && doMore.size > 0) {
                        Box {
                            OsIconButton(
                                icon = OsIcons.More,
                                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_tools),
                                onClick = { doMoreOpen = true },
                            )
                            // The same sheet the document screen opens, so a tool is offered in the same order in both places.
                            if (doMoreOpen) {
                                DoMoreSheet(
                                    top = doMore.top,
                                    rest = doMore.rest,
                                    advanced = doMore.advanced,
                                    documentTitle = state.title,
                                    onPick = { tool ->
                                        doMoreOpen = false
                                        onOpenTool(tool.destination)
                                    },
                                    onAllTools = {
                                        doMoreOpen = false
                                        onAllTools()
                                    },
                                    onDismiss = { doMoreOpen = false },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The search field with its options, the count, and the previous and next buttons. */
@Composable
private fun SearchBar(state: PdfViewerState, onAction: (PdfViewerAction) -> Unit, glass: GlassState) {
    val search = state.search
    val focus = LocalFocusManager.current
    GlassSurface(
        state = glass,
        modifier = Modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
        colorOverride = OsTheme.colors.paper,
        minTintAlpha = BAR_TINT_ALPHA,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_search_close),
                    onClick = {
                        focus.clearFocus()
                        onAction(PdfViewerAction.Search(open = false))
                    },
                )
                // The field's name is on its decoration, so TalkBack names it and still reads the words typed in it (A7-018). The
                // placeholder is the same name, so it is not read a second time.
                val findName = stringResource(ViewerR.string.os_feature_viewer_impl_search_hint)
                Box(
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (search.query.isEmpty()) {
                        Text(
                            text = findName,
                            style = BODY_STYLE,
                            color = OsTheme.colors.inkMuted,
                            maxLines = 1,
                            modifier = Modifier.clearAndSetSemantics { },
                        )
                    }
                    BasicTextField(
                        value = search.query,
                        onValueChange = { onAction(PdfViewerAction.SearchText(it)) },
                        singleLine = true,
                        textStyle = BODY_STYLE.copy(color = OsTheme.colors.ink),
                        cursorBrush = SolidColor(OsTheme.colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        // The keyboard's Search key goes to the next hit, as a browser's find bar does, and the keyboard goes away.
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                focus.clearFocus()
                                onAction(PdfViewerAction.SearchStep(1))
                            },
                        ),
                        decorationBox = { innerTextField -> NamedFieldDecoration(findName, innerTextField) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = resultsText(search),
                    style = AppType.pageCounter,
                    color = OsTheme.colors.inkMuted,
                    maxLines = 1,
                )
                OsIconButton(
                    icon = OsIcons.ChevronUp,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_search_previous),
                    enabled = search.hits.isNotEmpty(),
                    onClick = { onAction(PdfViewerAction.SearchStep(-1)) },
                )
                OsIconButton(
                    icon = OsIcons.ChevronDown,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_search_next),
                    enabled = search.hits.isNotEmpty(),
                    onClick = { onAction(PdfViewerAction.SearchStep(1)) },
                )
            }
            Row(
                modifier = Modifier.padding(start = 12.dp, top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_match_case),
                    selected = search.caseSensitive,
                    onClick = { onAction(PdfViewerAction.SearchOption(!search.caseSensitive, search.wholeWord)) },
                )
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_whole_word),
                    selected = search.wholeWord,
                    onClick = { onAction(PdfViewerAction.SearchOption(search.caseSensitive, !search.wholeWord)) },
                )
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_ignore_accents),
                    selected = search.ignoreAccents,
                    onClick = { onAction(PdfViewerAction.SearchAccents(!search.ignoreAccents)) },
                )
            }
        }
    }
}

@Composable
private fun resultsText(search: SearchUi): String = when {
    search.query.isBlank() -> ""
    search.running -> stringResource(ViewerR.string.os_feature_viewer_impl_search_running, search.hits.size)
    search.stopped -> stringResource(ViewerR.string.os_feature_viewer_impl_search_stopped)
    search.hits.isEmpty() -> stringResource(ViewerR.string.os_feature_viewer_impl_search_none)
    search.active < 0 -> pluralStringResource(ViewerR.plurals.os_feature_viewer_impl_search_found, search.hits.size, search.hits.size)
    else -> stringResource(ViewerR.string.os_feature_viewer_impl_search_position, search.active + 1, search.hits.size)
}

/**
 * The bottom tools: the page the person is on (its label and number, and the zoom), the scrubber, the way back and forward,
 * the three view modes, and go to page.
 */
@Composable
fun ChromeBottom(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    // While text is selected the selection bar takes the bottom of the screen, so the page controls wait.
    AnimatedVisibility(
        visible = state.chromeVisible && state.selection == null,
        enter = fadeIn() + slideInVertically { it },
        exit = fadeOut() + slideOutVertically { it },
        modifier = modifier,
    ) {
        GlassSurface(
            state = glass,
            modifier = Modifier.fillMaxWidth().padding(BAR_INSET),
            shape = BAR_SHAPE,
            colorOverride = OsTheme.colors.paper,
            minTintAlpha = BAR_TINT_ALPHA,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // At 200 % font the zoom and the fit chip take most of the row: the page number may wrap onto a second line rather
                    // than be cut off ("Page 12 of" with the total gone).
                    Text(
                        text = pageIndicator(state),
                        style = AppType.pageCounter,
                        color = OsTheme.colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_zoom, ViewerZoom.percent(state.zoom)),
                        style = AppType.pageCounter,
                        color = OsTheme.colors.inkMuted,
                        maxLines = 1,
                    )
                    // Fit page and fit width are one switch: the label names the zoom the tap goes to (A7a-D01).
                    OsChip(
                        text = stringResource(
                            if (state.fitPage) {
                                ViewerR.string.os_feature_viewer_impl_fit_width
                            } else {
                                ViewerR.string.os_feature_viewer_impl_fit_page
                            },
                        ),
                        selected = state.fitPage,
                        onClick = { onAction(PdfViewerAction.FitPage(!state.fitPage)) },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                PageScrubber(
                    page = state.currentPage,
                    pageCount = state.pageCount,
                    onPage = { onAction(PdfViewerAction.GoTo(it)) },
                    onScrub = { page, start -> onAction(PdfViewerAction.Scrub(page, start)) },
                    modifier = Modifier.fillMaxWidth().height(SCRUBBER_HEIGHT),
                )
                // The three view modes have a line of their own and wrap rather than scroll. Beside the buttons they had only the
                // width left between them, so "Page" was cut mid-pill on a 360 dp phone, and at 200 % font they could not fit at all.
                ViewModeChips(
                    mode = state.viewMode,
                    coverAlone = state.coverAlone,
                    onAction = onAction,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OsIconButton(
                            icon = OsIcons.Back,
                            contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_history_back),
                            enabled = state.canGoBack,
                            onClick = { onAction(PdfViewerAction.Back) },
                        )
                        OsIconButton(
                            icon = OsIcons.ChevronRight,
                            contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_history_forward),
                            enabled = state.canGoForward,
                            onClick = { onAction(PdfViewerAction.Forward) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    OsIconButton(
                        icon = OsIcons.Edit,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_enter),
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.Activate(true))) },
                    )
                    OsIconButton(
                        icon = OsIcons.Page,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_go_to),
                        onClick = { onAction(PdfViewerAction.ShowPanel(ViewerPanel.GO_TO)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun pageIndicator(state: PdfViewerState): String {
    val number = state.currentPage + 1
    return if (state.currentLabel.isNotBlank() && state.currentLabel != number.toString()) {
        stringResource(ViewerR.string.os_feature_viewer_impl_page_labelled, state.currentLabel, number, state.pageCount)
    } else {
        stringResource(ViewerR.string.os_feature_viewer_impl_page_of, number, state.pageCount)
    }
}

/**
 * The view modes, Scroll, Page and Spread. They wrap onto a second line when the font is large, so every one stays whole. Under
 * Spread, a chip puts the first page on its own, as a book's cover, instead of pairing it with the second.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewModeChips(
    mode: PdfViewMode,
    coverAlone: Boolean,
    onAction: (PdfViewerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_mode_continuous),
            selected = mode == PdfViewMode.CONTINUOUS,
            onClick = { onAction(PdfViewerAction.ViewMode(PdfViewMode.CONTINUOUS)) },
        )
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_mode_single),
            selected = mode == PdfViewMode.SINGLE_PAGE,
            onClick = { onAction(PdfViewerAction.ViewMode(PdfViewMode.SINGLE_PAGE)) },
        )
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_mode_spread),
            selected = mode == PdfViewMode.SPREAD,
            onClick = { onAction(PdfViewerAction.ViewMode(PdfViewMode.SPREAD)) },
        )
        if (mode == PdfViewMode.SPREAD) {
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_cover_alone),
                selected = coverAlone,
                onClick = { onAction(PdfViewerAction.CoverAlone(!coverAlone)) },
            )
        }
    }
}

/**
 * The scrubber: a line for the document with a mark for the page; a touch or a drag moves to the page under the finger.
 */
@Composable
private fun PageScrubber(
    page: Int,
    pageCount: Int,
    onPage: (Int) -> Unit,
    onScrub: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = OsTheme.colors.inkFaint
    // The knob is the orb's saffron, with a rim of the accent so it stands out on pale glass too.
    val mark = OsTheme.colors.accentFill
    val markRim = OsTheme.colors.accent
    val label = stringResource(ViewerR.string.os_feature_viewer_impl_scrubber)
    val lastPage = (pageCount - 1).coerceAtLeast(1).toFloat()
    fun pageAt(x: Float, width: Float): Int {
        if (pageCount <= 1 || width <= 0f) return 0
        // The nearest page, as the knob is drawn: a truncated position sent a touch on a page's mark to the page before it.
        return (x / width * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
    }
    Canvas(
        modifier = modifier
            .semantics {
                contentDescription = label
                // A slider to TalkBack: its position is the page, and each page is one step, so a swipe moves it a page at a time.
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = page.toFloat(),
                    range = 0f..lastPage,
                    steps = (pageCount - 2).coerceAtLeast(0),
                )
                setProgress { target ->
                    if (pageCount <= 1) return@setProgress false
                    onPage(target.roundToInt().coerceIn(0, pageCount - 1))
                    true
                }
            }
            .pointerInput(pageCount) {
                detectTapGestures(onTap = { onPage(pageAt(it.x, size.width.toFloat())) })
            }
            .pointerInput(pageCount) {
                detectDragGestures(
                    onDragStart = { onScrub(pageAt(it.x, size.width.toFloat()), true) },
                    onDrag = { change, _ ->
                        change.consume()
                        onScrub(pageAt(change.position.x, size.width.toFloat()), false)
                    },
                )
            },
    ) {
        val y = size.height / 2f
        drawLine(color = ink, start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = TRACK_STROKE.toPx())
        val fraction = if (pageCount <= 1) 0f else page.toFloat() / (pageCount - 1)
        val x = fraction * size.width
        drawCircle(color = mark, radius = KNOB_RADIUS.toPx(), center = Offset(x, y))
        drawCircle(color = markRim, radius = KNOB_RADIUS.toPx(), center = Offset(x, y), style = Stroke(width = 1.dp.toPx()))
    }
}

/** The panels that slide up over the pages: the outline, the pages, and go to page. */
@Composable
fun PanelHost(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
) {
    val panel = state.panel ?: return
    Box(modifier = Modifier.fillMaxWidth()) {
        when (panel) {
            ViewerPanel.OUTLINE -> PanelSheet(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_outline),
                glass = glass,
                onClose = { onAction(PdfViewerAction.ShowPanel(null)) },
            ) {
                OutlineList(outline = state.outline, onAction = onAction)
            }

            ViewerPanel.THUMBNAILS -> PanelSheet(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_pages),
                glass = glass,
                onClose = { onAction(PdfViewerAction.ShowPanel(null)) },
            ) {
                ThumbnailGrid(state = state, images = images, onAction = onAction)
            }

            ViewerPanel.GO_TO -> PanelSheet(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_go_to),
                glass = glass,
                onClose = { onAction(PdfViewerAction.ShowPanel(null)) },
            ) {
                GoToField(missing = state.goToMissing, onAction = onAction)
            }

            ViewerPanel.TEXT_ACTIONS -> PanelSheet(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_text_actions_title),
                glass = glass,
                onClose = { onAction(PdfViewerAction.ShowPanel(null)) },
            ) {
                TextActionsPanel(text = state.selection?.text.orEmpty())
            }

            ViewerPanel.READING -> PanelSheet(
                title = stringResource(ViewerR.string.os_feature_viewer_impl_reading_title),
                glass = glass,
                onClose = { onAction(PdfViewerAction.ShowPanel(null)) },
            ) {
                ReadingPanel(
                    theme = state.theme,
                    keepAwake = state.keepAwake,
                    passwordRemembered = state.passwordRemembered,
                    onAction = onAction,
                )
            }
        }
    }
}

@Composable
private fun PanelSheet(
    title: String,
    glass: GlassState,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        GlassSurface(
            state = glass,
            modifier = Modifier.fillMaxWidth().heightIn(max = PANEL_MAX_HEIGHT),
            shape = PANEL_SHAPE,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = TITLE_STYLE,
                        color = OsTheme.colors.ink,
                        modifier = Modifier.weight(1f),
                    )
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_panel_close),
                        onClick = onClose,
                    )
                }
                content()
            }
        }
    }
}

@Composable
private fun OutlineList(outline: List<PdfOutlineItem>?, onAction: (PdfViewerAction) -> Unit) {
    when {
        outline == null -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_outline_loading),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )

        outline.isEmpty() -> Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_outline_empty),
            style = BODY_STYLE,
            color = OsTheme.colors.inkMuted,
        )

        else -> LazyColumn(modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(outline) { _, item ->
                val untitled = stringResource(ViewerR.string.os_feature_viewer_impl_untitled)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = ITEM_HEIGHT)
                        .clickable(enabled = item.target != null) { onAction(PdfViewerAction.OutlineItem(item)) }
                        // Indented by level, to a limit: a deep outline would otherwise leave no width for its titles (A7a-004).
                        .padding(start = (min(item.depth, OUTLINE_MAX_INDENT_LEVELS) * OUTLINE_INDENT_DP).dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title.ifBlank { untitled },
                        style = BODY_STYLE,
                        color = if (item.target == null) OsTheme.colors.inkFaint else OsTheme.colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThumbnailGrid(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val visible by remember {
        derivedStateOf {
            val infos = gridState.layoutInfo.visibleItemsInfo
            (infos.firstOrNull()?.index ?: 0) to (infos.lastOrNull()?.index ?: 0)
        }
    }
    LaunchedEffect(visible) {
        onAction(PdfViewerAction.ThumbnailsVisible(visible.first, visible.second))
    }
    val pages = remember(state.pageCount) { List(state.pageCount) { it } }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = THUMBNAIL_CELL),
        state = gridState,
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(pages) { _, page ->
            val label = stringResource(ViewerR.string.os_feature_viewer_impl_thumbnail, page + 1)
            // The size the preview is drawn at is the one the renderer uses: the content box with trim margins on, the whole page
            // otherwise. The key must be built from the same size, or the thumbnail is never found.
            val size = state.layoutSize(page) ?: state.layoutSize(0) ?: PdfSize(FALLBACK_WIDTH, FALLBACK_HEIGHT)
            val key = TileKey.preview(page, ViewerPlan.previewLevel(size, ViewerPlan.THUMBNAIL_EDGE_PX))
            val bitmap = images[key]
            Column(
                modifier = Modifier
                    .clickable {
                        onAction(PdfViewerAction.GoTo(page))
                        onAction(PdfViewerAction.ShowPanel(null))
                    }
                    .semantics {
                        contentDescription = label
                        role = Role.Button
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(THUMBNAIL_IMAGE)
                        .background(OsTheme.colors.surfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bitmap != null) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            // The page's picture, fitted inside the cell and centred in it.
                            val fit = minOf(this.size.width / bitmap.width, this.size.height / bitmap.height)
                            val width = (bitmap.width * fit).roundToInt().coerceAtLeast(1)
                            val height = (bitmap.height * fit).roundToInt().coerceAtLeast(1)
                            drawImage(
                                image = bitmap.asImageBitmap(),
                                dstOffset = IntOffset(
                                    ((this.size.width - width) / 2f).roundToInt(),
                                    ((this.size.height - height) / 2f).roundToInt(),
                                ),
                                dstSize = IntSize(width, height),
                            )
                        }
                    }
                }
                Text(
                    text = (page + 1).toString(),
                    style = AppType.pageCounter,
                    color = if (page == state.currentPage) OsTheme.colors.accent else OsTheme.colors.inkMuted,
                )
            }
        }
    }
}

@Composable
private fun GoToField(missing: Boolean, onAction: (PdfViewerAction) -> Unit) {
    // Kept across a rotation: a page number typed and then turned by the device is not lost (a page label is not a secret).
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val goToHint = stringResource(ViewerR.string.os_feature_viewer_impl_go_to_hint)
    val submit = {
        focus.clearFocus()
        onAction(PdfViewerAction.GoToText(text))
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(OsTheme.colors.field, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = goToHint,
                        style = BODY_STYLE,
                        color = OsTheme.colors.inkMuted,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = BODY_STYLE.copy(color = OsTheme.colors.ink),
                    cursorBrush = SolidColor(OsTheme.colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) submit() }),
                    decorationBox = { innerTextField -> NamedFieldDecoration(goToHint, innerTextField) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            OsPrimaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_go),
                onClick = submit,
                // A blank page is not asked for; the keyboard's Go key is held to the same rule.
                enabled = text.isNotBlank(),
            )
        }
        if (missing) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_go_to_missing),
                style = BODY_STYLE,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/**
 * The question asked before a link that leads outside the document is opened. The app never fetches the address itself: the
 * person's browser does, if they say so.
 */
@Composable
fun ExternalLinkQuestion(
    uri: String?,
    glass: GlassState,
    onOpen: (String) -> Unit,
    onCancel: () -> Unit,
) {
    if (uri == null) return
    // A link the PDF carries to any other address (file:, intent:, javascript:) is shown as it is, and is never offered to open.
    val openable = isOpenableLink(uri)
    Box(
        modifier = Modifier.fillMaxSize().clickable(onClick = onCancel),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlassSurface(
            state = glass,
            modifier = Modifier
                .fillMaxWidth()
                .padding(BAR_INSET)
                // Taps on the panel itself stay on the panel and do not reach the scrim, which would close it.
                .pointerInput(Unit) { detectTapGestures(onTap = {}) },
            shape = PANEL_SHAPE,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text(
                    text = stringResource(
                        if (openable)
                            ViewerR.string.os_feature_viewer_impl_external_title
                        else
                            ViewerR.string.os_feature_viewer_impl_external_refused_title,
                    ),
                    style = TITLE_STYLE,
                    color = OsTheme.colors.ink,
                )
                Text(
                    text = stringResource(
                        if (openable)
                            ViewerR.string.os_feature_viewer_impl_external_message
                        else
                            ViewerR.string.os_feature_viewer_impl_external_refused,
                        uri,
                    ),
                    style = BODY_STYLE,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (openable) {
                        OsTextButton(
                            text = stringResource(ViewerR.string.os_feature_viewer_impl_cancel),
                            onClick = onCancel,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OsPrimaryButton(
                            text = stringResource(ViewerR.string.os_feature_viewer_impl_external_open),
                            onClick = { onOpen(uri) },
                        )
                    } else {
                        OsTextButton(
                            text = stringResource(ViewerR.string.os_feature_viewer_impl_panel_close),
                            onClick = onCancel,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether a link the PDF carries may be opened in the browser. Only web addresses and mail are: a PDF can name any scheme, and a
 * file: or intent: address is not one the person was asked to leave the document for.
 */
internal fun isOpenableLink(uri: String): Boolean =
    uri.trim().substringBefore(':', missingDelimiterValue = "").lowercase(Locale.ROOT) in OPENABLE_SCHEMES

private val OPENABLE_SCHEMES = setOf("http", "https", "mailto")

// From the design system, which carries Mona Sans: a style with no family here drew these sheets in the system face.
private val TITLE_STYLE = AppType.sheetTitle

/** The smallest the viewer's file name steps down to before it is cut (D3-012). */
private val TITLE_MIN_SIZE = 13.sp
private val BODY_STYLE = AppType.sheetBody.copy(textAlign = TextAlign.Start)
// A touch target: the scrubber is a slider, so it keeps the 48 dp minimum a control has (28 dp was too thin to hit on a phone).
private val SCRUBBER_HEIGHT: Dp = 48.dp
private val PANEL_MAX_HEIGHT: Dp = 480.dp
private val TRACK_STROKE: Dp = 2.dp
private val KNOB_RADIUS: Dp = 6.dp
private const val OUTLINE_INDENT_DP = 16
private const val OUTLINE_MAX_INDENT_LEVELS = 5
private const val FALLBACK_WIDTH = 612f
private const val FALLBACK_HEIGHT = 792f
