// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.ConfirmDeleteForeverSheet
import app.openscanner.core.designsystem.component.CountdownRing
import app.openscanner.core.designsystem.component.DockFade
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDangerButton
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsDoneCard
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsFailureCard
import app.openscanner.core.designsystem.component.OsGap
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsLoadingGate
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuDivider
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPageSheet
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsProgressCard
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSkeletonChip
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsSkeletonText
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PageRing
import app.openscanner.core.designsystem.component.PageStackThumbnail
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.developSweep
import app.openscanner.core.designsystem.motion.processingShimmer
import app.openscanner.core.designsystem.motion.riseIn
import app.openscanner.core.designsystem.motion.settle
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.ui.AdvancedOptionRow
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.OsBeforeAfter
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsPagePager
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.rememberSplit
import kotlinx.coroutines.delay

/**
 * The design-system gallery: a debug-only screen that mirrors the prototype's DesignSystem board.
 *
 * It exists so the design can be *checked* rather than trusted. The plan's own acceptance step is to
 * "compare the gallery side by side with the prototype artifact", which is only possible if the
 * gallery renders every token and every component in one place.
 *
 * Sections follow the prototype board, and each one answers a question a reviewer would otherwise have
 * to read source to answer:
 *
 * - **colour**: all nineteen tokens, drawn as swatches rather than listed as names, because a token's
 *   value is a colour and a name tells you nothing about whether it looks right.
 * - **type**: every step of the scale at its real size, so a hierarchy problem is visible.
 * - **glass**: the three tiers side by side, which is the only way to see whether the tint and rim
 *   read as glass or as a grey box.
 * - **components**: every public component in its states, including disabled and selected, because a
 *   component that only looks right when enabled is half-designed.
 *
 * Everything a reader sees is a string resource except the *names* of tokens and type steps, which are
 * identifiers from the board: translating "displayLarge" into a word would make the board useless as a
 * reference, so those stay as they are written in the design system's own source.
 */
@Composable
fun DesignGalleryScreen(modifier: Modifier = Modifier) {
    // "Preview as" (R.1): the gallery can show every part in either theme, any glass tier, right to left and at 200 %
    // text without changing the app's settings. 0 means "as the app is".
    var themeChoice by rememberSaveable { mutableIntStateOf(0) }
    var tierChoice by rememberSaveable { mutableIntStateOf(0) }
    var rtl by rememberSaveable { mutableStateOf(false) }
    var largeText by rememberSaveable { mutableStateOf(false) }
    OsScreen(
        title = stringResource(R.string.os_gallery_title),
        subtitle = stringResource(R.string.os_gallery_subtitle),
        modifier = modifier,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            PreviewAsControls(
                themeChoice = themeChoice,
                onTheme = { themeChoice = it },
                tierChoice = tierChoice,
                onTier = { tierChoice = it },
                rtl = rtl,
                onRtl = { rtl = it },
                largeText = largeText,
                onLargeText = { largeText = it },
            )
            PreviewAs(themeChoice = themeChoice, tierChoice = tierChoice, rtl = rtl, largeText = largeText) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item { ColourSection() }
                    item { TypeSection() }
                    item { GlassSection() }
                    item { MotionSection() }
                    item { ButtonsSection() }
                    item { RowsSection() }
                    item { FeedbackSection() }
                    item { OrbSection() }
                    item { TitleBarsSection() }
                    item { MenusAndSheetsSection() }
                    item { StatesSection() }
                    item { WorkbenchSection() }
                    item { AdvancedSection() }
                    item { Spacer(Modifier.height(96.dp)) }
                }
            }
        }
    }
}

/** The "Preview as" controls: theme, glass tier, right to left and 200 % text, each defaulting to the app's own. */
@Composable
private fun PreviewAsControls(
    themeChoice: Int,
    onTheme: (Int) -> Unit,
    tierChoice: Int,
    onTier: (Int) -> Unit,
    rtl: Boolean,
    onRtl: (Boolean) -> Unit,
    largeText: Boolean,
    onLargeText: (Boolean) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.os_gallery_r1_preview_as),
            color = OsTheme.colors.inkFaint,
            style = AppType.sectionHeader,
        )
        val themeLabels = listOf(
            R.string.os_gallery_r1_preview_app,
            R.string.os_gallery_r1_preview_light,
            R.string.os_gallery_r1_preview_dark,
        )
        OsSegmentedControl(
            options = themeLabels.indices.toList(),
            selected = themeChoice,
            onSelect = onTheme,
            label = { stringResource(themeLabels[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
        val tierLabels = listOf(R.string.os_gallery_r1_preview_app, R.string.glass_full, R.string.glass_reduced, R.string.glass_frosted)
        OsSegmentedControl(
            options = tierLabels.indices.toList(),
            selected = tierChoice,
            onSelect = onTier,
            label = { stringResource(tierLabels[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    OsSwitchRow(title = stringResource(R.string.os_gallery_r1_preview_rtl), checked = rtl, onCheckedChange = onRtl)
    OsSwitchRow(title = stringResource(R.string.os_gallery_r1_preview_large_text), checked = largeText, onCheckedChange = onLargeText)
}

/** Draws [content] in the chosen theme, tier, direction and text size; with every choice at 0/off it changes nothing. */
@Composable
private fun PreviewAs(
    themeChoice: Int,
    tierChoice: Int,
    rtl: Boolean,
    largeText: Boolean,
    content: @Composable () -> Unit,
) {
    val spec = OsTheme.spec
    val density = LocalDensity.current
    val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
    val scaled = if (largeText) Density(density.density, fontScale = 2f) else density
    val inner: @Composable () -> Unit = {
        CompositionLocalProvider(LocalLayoutDirection provides direction, LocalDensity provides scaled) { content() }
    }
    if (themeChoice == 0 && tierChoice == 0) {
        inner()
        return
    }
    val dark = when (themeChoice) {
        1 -> false
        2 -> true
        else -> spec.dark
    }
    val tier = when (tierChoice) {
        1 -> GlassTier.FULL
        2 -> GlassTier.REDUCED
        3 -> GlassTier.FROSTED
        else -> spec.glass.tier
    }
    OpenScannerTheme(
        themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
        themeFamily = spec.familyId,
        glassTier = tier,
        reduceMotion = !spec.motion.animationsEnabled,
        forceDark = dark,
    ) {
        PaperSurface { inner() }
    }
}

/** R.1: the solid collapsed title bar (with a subtitle and a back arrow) beside the clear one it replaces, and chips. */
@Composable
private fun TitleBarsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_r1_section_bars))
    val glass = rememberGlassState()
    val clearGlass = rememberGlassState()
    Column(
        Modifier
            .fillMaxWidth()
            // The bars pad for the status bar in a real screen; here they sit mid-list.
            .consumeWindowInsets(WindowInsets.systemBars)
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(OsTheme.shape.card))) {
            // Rows under the bar, so the reviewer can see they do not read through it.
            Column(Modifier.fillMaxSize().glassSource(glass).padding(top = 30.dp, start = 16.dp)) {
                repeat(4) {
                    Text(
                        stringResource(R.string.os_gallery_r1_sample_document),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            OsCollapsedTitleBar(
                title = stringResource(R.string.os_gallery_r1_sample_library),
                subtitle = stringResource(R.string.os_gallery_r1_sample_month),
                collapse = { 1f },
                glassState = glass,
                trailing = {
                    OsIconButton(icon = OsIcons.Search, contentDescription = stringResource(R.string.os_gallery_cd_search), onClick = {})
                },
            )
        }
        Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(OsTheme.shape.card))) {
            Column(Modifier.fillMaxSize().glassSource(clearGlass).padding(top = 30.dp, start = 16.dp)) {
                repeat(4) {
                    Text(
                        stringResource(R.string.os_gallery_r1_sample_document),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            OsCollapsedTitleBar(
                title = stringResource(R.string.os_gallery_r1_sample_document),
                collapse = { 1f },
                glassState = clearGlass,
                solid = false,
                leading = { OsBackButton(onClick = {}) },
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsChip(text = stringResource(R.string.os_gallery_selected), selected = true, onClick = {})
            OsChip(text = stringResource(R.string.os_gallery_unselected), onClick = {})
            OsChip(text = stringResource(R.string.os_gallery_r1_sample_newest), leading = OsIcons.Sliders, onClick = {})
            OsChip(text = stringResource(R.string.os_gallery_disabled), enabled = false, onClick = {})
        }
        // The dock fade over a few rows: the last row softens before the dock would sit on it.
        Box(Modifier.fillMaxWidth().height(140.dp)) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(5) { OsSkeletonRow() }
            }
            DockFade(Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** R.1: the anchored menu, the shared bottom sheet and the confirm sheet (each opens for real). */
@Composable
private fun MenusAndSheetsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_r1_section_menus))
    var sheetOpen by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsMenuButton {
            OsMenuItem(stringResource(R.string.os_gallery_r1_menu_select), onClick = {}, icon = OsIcons.Check)
            OsMenuItem(stringResource(R.string.os_gallery_r1_menu_import), onClick = {}, icon = OsIcons.Download)
            OsMenuItem(stringResource(R.string.os_gallery_r1_menu_trash), onClick = {}, icon = OsIcons.Delete, trailing = "3")
            OsMenuDivider()
            OsMenuItem(stringResource(R.string.os_gallery_r1_menu_delete_folder), onClick = {}, danger = true)
        }
        OsSecondaryButton(text = stringResource(R.string.os_gallery_r1_open_sheet), onClick = { sheetOpen = true })
        OsSecondaryButton(text = stringResource(R.string.os_gallery_r1_open_confirm), onClick = { confirmOpen = true })
    }
    if (sheetOpen) {
        OsBottomSheet(
            onDismiss = { sheetOpen = false },
            title = stringResource(R.string.os_gallery_r1_sheet_title),
            subtitle = stringResource(R.string.os_gallery_r1_sheet_subtitle),
        ) {
            OsListRow(
                title = stringResource(R.string.os_gallery_row_title_subtitle),
                subtitle = stringResource(R.string.os_gallery_row_subtitle),
            )
            OsPrimaryButton(text = stringResource(R.string.os_gallery_button_primary), onClick = {
                sheetOpen = false
            }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (confirmOpen) {
        ConfirmDeleteForeverSheet(
            name = stringResource(R.string.os_gallery_r1_sample_document),
            pageCount = 2,
            onConfirm = { confirmOpen = false },
            onDismiss = { confirmOpen = false },
        )
    }
    // The danger button on its own, as the confirm draws it.
    OsDangerButton(
        text = stringResource(R.string.os_gallery_r1_menu_delete_folder),
        onClick = {},
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/** R.1: the states kit: skeletons, a load that can be replayed, progress with numbers, done, and both failures. */
@Composable
private fun StatesSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_r1_section_states))
    var loadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(loadKey) {
        if (loadKey > 0) {
            loading = true
            delay(GALLERY_LOAD_MILLIS)
            loading = false
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            OsSkeletonPageStack(Modifier.width(76.dp), tilt = -1.4f)
            OsSkeletonPageStack(Modifier.width(76.dp), tilt = 0.7f)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsSkeletonText(lines = 3)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OsSkeletonChip()
                    OsSkeletonChip(width = 56.dp)
                }
            }
        }
        // Replay a 1.5 s load through the loading gate: nothing for 300 ms, then the skeleton, then the content.
        OsTextButton(text = stringResource(R.string.os_gallery_motion_replay), onClick = { loadKey++ })
        OsLoadingGate(
            loading = loading,
            skeleton = { OsSkeletonRow() },
            loadingLabel = stringResource(R.string.os_gallery_r1_loading_label),
        ) {
            OsListRow(
                title = stringResource(R.string.os_gallery_r1_sample_document),
                subtitle = stringResource(R.string.os_gallery_r1_sample_month),
            )
        }
        OsProgressCard(
            title = stringResource(R.string.os_gallery_r1_reading_text),
            fraction = 0.25f,
            count = osPageOf(3, 12),
            icon = OsIcons.Text,
            secondsLeft = 37,
            onStop = {},
        )
        OsDoneCard(
            title = stringResource(R.string.os_gallery_r1_made_smaller),
            detail = stringResource(R.string.os_gallery_r1_made_smaller_detail),
            nextStep = stringResource(R.string.os_gallery_r1_share_smaller),
            onNextStep = {},
            onUndo = {},
        )
        OsFailureCard(
            reason = stringResource(R.string.os_gallery_r1_page_unreadable),
            onFix = {},
            details = stringResource(R.string.os_gallery_r1_failure_details),
        )
    }
    OsFailure(
        title = stringResource(R.string.os_gallery_r1_locked_title),
        reason = stringResource(R.string.os_gallery_r1_locked_reason),
        fixLabel = stringResource(R.string.os_gallery_r1_enter_password),
        onFix = {},
        otherWayLabel = stringResource(R.string.os_gallery_r1_open_elsewhere),
        onOtherWay = {},
        details = stringResource(R.string.os_gallery_r1_failure_details),
        art = { OsPageSheet(Modifier.size(width = 72.dp, height = 96.dp), ring = PageRing.FAILED) },
    )
}

/** R.1: the workbench with a before/after split, its pager and Advanced, and the list frame. */
@Composable
private fun WorkbenchSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_r1_section_workbench))
    val split = rememberSplit()
    var quality by remember { mutableIntStateOf(1) }
    var page by remember { mutableIntStateOf(1) }
    val qualities =
        listOf(R.string.os_gallery_r1_quality_best, R.string.os_gallery_r1_quality_balanced, R.string.os_gallery_r1_quality_smallest)
    Box(
        Modifier
            .fillMaxWidth()
            .height(680.dp)
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .consumeWindowInsets(WindowInsets.systemBars),
    ) {
        OsWorkbench(
            title = stringResource(R.string.os_gallery_r1_compress_title),
            meta = stringResource(R.string.os_gallery_r1_sample_document),
            onBack = {},
            primaryLabel = stringResource(R.string.os_gallery_r1_compress_run),
            onPrimary = {},
            sheetHeading = stringResource(R.string.os_gallery_r1_size_after),
            sheetHeadingMeta = stringResource(R.string.os_gallery_r1_size_before),
            advancedInside = listOf(
                stringResource(R.string.os_gallery_r1_adv_fonts),
                stringResource(R.string.os_gallery_r1_adv_images),
                stringResource(R.string.os_gallery_r1_adv_streams),
                stringResource(R.string.os_gallery_r1_adv_archive),
            ),
            advanced = {
                AdvancedOptionRow(
                    name = stringResource(R.string.os_gallery_r1_adv_archive_name),
                    term = stringResource(R.string.os_gallery_r1_adv_archive_term),
                    description = stringResource(R.string.os_gallery_r1_adv_archive_description),
                    trailing = { Switch(checked = false, onCheckedChange = {}) },
                )
            },
            page = {
                OsBeforeAfter(
                    before = { Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) },
                    after = { Box(Modifier.fillMaxSize().background(OsTheme.colors.field)) },
                    split = split.value,
                    onSplitChange = split.onChange,
                    beforeFigure = stringResource(R.string.os_gallery_r1_figure_before),
                    afterFigure = stringResource(R.string.os_gallery_r1_figure_after),
                )
            },
            belowPage = { OsPagePager(page = page, pageCount = 12, onPageChange = { page = it }) },
            options = {
                OsSegmentedControl(
                    options = qualities.indices.toList(),
                    selected = quality,
                    onSelect = { quality = it },
                    label = { stringResource(qualities[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }
    OsGap(2)
    Box(
        Modifier
            .fillMaxWidth()
            .height(300.dp)
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .consumeWindowInsets(WindowInsets.systemBars),
    ) {
        OsWorkbenchListFrame(
            title = stringResource(R.string.os_gallery_r1_list_title),
            onBack = {},
            meta = stringResource(R.string.os_gallery_r1_sample_month),
            primaryLabel = stringResource(R.string.os_gallery_r1_list_primary),
            onPrimary = {},
            job = WorkbenchJob.Working(
                title = stringResource(R.string.os_gallery_r1_reading_text),
                fraction = 0.58f,
                count = osPageOf(7, 12),
            ),
        ) { listModifier ->
            Column(listModifier) { repeat(3) { OsSkeletonRow() } }
        }
    }
}

/** R.1: the Advanced row (always last in its group) and an option inside, with its searchable term. */
@Composable
private fun AdvancedSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_r1_section_advanced))
    OsListRow(
        title = stringResource(R.string.os_gallery_row_title_subtitle),
        subtitle = stringResource(R.string.os_gallery_row_subtitle),
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    AdvancedRow(
        inside = listOf(
            stringResource(R.string.os_gallery_r1_adv_archive),
            stringResource(R.string.os_gallery_r1_adv_password),
            stringResource(R.string.os_gallery_r1_adv_fonts),
            stringResource(R.string.os_gallery_r1_adv_images),
            stringResource(R.string.os_gallery_r1_adv_streams),
            stringResource(R.string.os_gallery_r1_adv_text_layer),
        ),
        onClick = {},
    )
    OsDivider()
    AdvancedOptionRow(
        name = stringResource(R.string.os_gallery_r1_adv_archive_name),
        term = stringResource(R.string.os_gallery_r1_adv_archive_term),
        description = stringResource(R.string.os_gallery_r1_adv_archive_description),
        trailing = { Switch(checked = true, onCheckedChange = {}) },
    )
}

/** How long the gallery's replayable load takes: long enough to pass the 300 ms gate and show the skeleton. */
private const val GALLERY_LOAD_MILLIS = 1_500L

/**
 * The motion vocabulary, each piece replayable (M1 task 1.2-09).
 *
 * ## Why a gallery has a motion section at all
 *
 * Every other section shows a *state*, and a state can be reviewed in a screenshot. Motion cannot: it is the
 * one part of the design system whose whole subject is the transition, and the screenshot lane photographs a
 * single instant of it — which is to say, none of it. So this section exists to be **looked at on a device**,
 * and each piece gets a replay control because a one-shot animation fires once and is gone.
 *
 * ## What it deliberately does not do
 *
 * It does not try to be a timeline editor, and the pieces are **not** driven by a shared clock. Each one runs
 * on its own `Animatable` exactly as it does in the app, so what a reviewer watches here is the real
 * behaviour — including its real duration — rather than a re-timed demonstration. A gallery that showed a
 * slower version of a spring would be a gallery that lied about the thing it exists to check.
 *
 * Under reduce motion the pieces render their resting end states and the replay chips say so, which is itself
 * worth seeing: it is how a reviewer confirms 1.2-05 without turning the system setting off and on.
 */
@Composable
private fun MotionSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_motion))
    val motion = OsTheme.motion

    Text(
        text = if (motion.animationsEnabled) {
            stringResource(R.string.os_gallery_motion_on)
        } else {
            stringResource(R.string.os_gallery_motion_reduced)
        },
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )

    // A rising replay: bumping the key re-runs `riseIn`, which is how a one-shot is watched twice.
    var riseKey by remember { mutableIntStateOf(0) }
    MotionPiece(
        name = stringResource(R.string.os_gallery_motion_rise_in),
        onReplay = { riseKey++ },
    ) {
        // `key(...)` is a composable that **replaces the subtree** when its argument changes, and that is what
        // restarts `riseIn`'s `Animatable`. Re-setting a value under the same key would leave the effect
        // running and the piece would never rise again — the replay would appear to do nothing at all.
        key(riseKey) {
            Box(
                Modifier
                    .size(width = 120.dp, height = 32.dp)
                    .riseIn(index = 0),
            ) {
                Box(Modifier.fillMaxSize().background(OsTheme.colors.accentSoft))
            }
        }
    }

    var settleKey by remember { mutableIntStateOf(0) }
    MotionPiece(
        name = stringResource(R.string.os_gallery_motion_settle),
        onReplay = { settleKey++ },
    ) {
        key(settleKey) {
            Box(
                Modifier
                    .size(width = 120.dp, height = 32.dp)
                    .settle(visible = true, fromScale = 0.5f, fromAlpha = 0f),
            ) {
                Box(Modifier.fillMaxSize().background(OsTheme.colors.accentSoft))
            }
        }
    }

    // A page stack, so `PageStackThumbnail`'s press fan is reviewable — it is the piece the library uses and
    // the one a screenshot most obviously cannot show, because the fan only exists while a finger is down.
    val stackInteraction = remember { MutableInteractionSource() }
    MotionPiece(name = stringResource(R.string.os_gallery_motion_fan), onReplay = null) {
        PageStackThumbnail(pageCount = 3, interaction = stackInteraction)
    }

    MotionPiece(name = stringResource(R.string.os_gallery_motion_shimmer), onReplay = null) {
        Box(
            Modifier
                .size(width = 120.dp, height = 32.dp)
                .clip(RoundedCornerShape(OsTheme.shape.chip))
                .background(OsTheme.colors.surfaceRaised)
                .processingShimmer(),
        )
    }

    var developKey by remember { mutableIntStateOf(0) }
    MotionPiece(
        name = stringResource(R.string.os_gallery_motion_develop),
        onReplay = { developKey++ },
    ) {
        Box(
            Modifier
                .size(width = 120.dp, height = 48.dp)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .background(OsTheme.colors.surface)
                .developSweep(key = developKey),
        )
    }
}

/**
 * One motion piece: its name, an optional replay chip, and the piece itself.
 *
 * The replay control is `null` for the two continuous pieces — a shimmer runs for as long as it is mounted and
 * `PageStackThumbnail` responds to a press — and passing `null` rather than showing a chip that does nothing is
 * the point: a control that appears to act and does not is worse than no control.
 */
@Composable
private fun MotionPiece(
    name: String,
    onReplay: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { content() }
        Text(
            text = name,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (onReplay != null) {
            OsTextButton(
                text = stringResource(R.string.os_gallery_motion_replay),
                onClick = onReplay,
            )
        }
    }
}

/** Every colour token, as a swatch with its name. */
@Composable
private fun ColourSection() {
    val colors = OsTheme.colors
    val tokens = listOf(
        "paper" to colors.paper,
        "ink" to colors.ink,
        "inkMuted" to colors.inkMuted,
        "inkFaint" to colors.inkFaint,
        "accent" to colors.accent,
        "onAccent" to colors.onAccent,
        "accentSoft" to colors.accentSoft,
        "background" to colors.background,
        "surface" to colors.surface,
        "surfaceRaised" to colors.surfaceRaised,
        // The two roles the 1.2-03 audit added: the board names `--field` and `--card`, and the code did not
        // have them. They are drawn **composited over the background**, because both are low-alpha washes and
        // a swatch of a 5 % white on a black card would show nothing at all — which is exactly the way the
        // paper-texture bug hid, and the reason a token gallery has to show what a token looks like *in use*
        // rather than what its raw value is.
        "field (over background)" to colors.field.compositeOver(colors.background),
        "card (over background)" to colors.card.compositeOver(colors.background),
        "outline" to colors.outline,
        "scrim" to colors.scrim,
        "onGlass" to colors.onGlass,
        "onGlassMuted" to colors.onGlassMuted,
        "rim" to colors.rim,
        "error" to colors.error,
        "onError" to colors.onError,
        "success" to colors.success,
        "warning" to colors.warning,
    )
    OsSectionHeader(stringResource(R.string.os_gallery_section_colour))
    // Two per row: a swatch wide enough to judge a tint needs half the width, and a row of nineteen
    // tiny squares tells a reviewer nothing.
    tokens.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)) {
            pair.forEach { (name, colour) ->
                ColourSwatch(name = name, colour = colour, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ColourSwatch(name: String, colour: Color, modifier: Modifier = Modifier) {
    Row(modifier.padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(colour),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = name,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** The type scale at its real size. */
@Composable
private fun TypeSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_type))
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("displayLarge", style = MaterialTheme.typography.displayLarge, color = OsTheme.colors.ink)
        Text("headlineMedium", style = MaterialTheme.typography.headlineMedium, color = OsTheme.colors.ink)
        Text("titleLarge", style = MaterialTheme.typography.titleLarge, color = OsTheme.colors.ink)
        Text("bodyLarge", style = MaterialTheme.typography.bodyLarge, color = OsTheme.colors.inkMuted)
        Text("labelLarge", style = MaterialTheme.typography.labelLarge, color = OsTheme.colors.inkMuted)
        Text("AppType.sectionHeader", style = AppType.sectionHeader, color = OsTheme.colors.inkFaint)
        Text("AppType.pageCounter", style = AppType.pageCounter, color = OsTheme.colors.inkMuted)
        Text("AppType.metadata", style = AppType.metadata, color = OsTheme.colors.inkFaint)
    }
}

/** The three glass tiers, side by side over a coloured field so the tint is visible. */
@Composable
private fun GlassSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_glass))
    val glassState = rememberGlassState()
    // The tier and its label together. Passing only the label is what made all three tiles look the same:
    // `GlassSurface` falls back to the theme's tier when `tierOverride` is null, so the section drew FULL
    // three times and showed a reviewer that the three tiers were identical.
    val tiers = listOf(
        GlassTier.FULL to R.string.glass_full,
        GlassTier.REDUCED to R.string.glass_reduced,
        GlassTier.FROSTED to R.string.glass_frosted,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        tiers.forEach { (tier, label) ->
            Box(
                Modifier
                    .weight(1f)
                    .height(96.dp)
                    // A checker of accent and ink behind each tier, because glass over a flat colour is
                    // indistinguishable from a flat colour.
                    .background(OsTheme.colors.accentSoft),
            ) {
                GlassSurface(
                    state = glassState,
                    modifier = Modifier.fillMaxSize(),
                    tierOverride = tier,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(label),
                            color = OsTheme.colors.onGlass,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** Every button, including the disabled state. */
@Composable
private fun ButtonsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_buttons))
    val disabled = stringResource(R.string.os_gallery_disabled)
    Column(Modifier.padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsPrimaryButton(text = stringResource(R.string.os_gallery_button_primary), onClick = {})
            Spacer(Modifier.width(10.dp))
            OsPrimaryButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsSecondaryButton(
                text = stringResource(R.string.os_gallery_button_secondary),
                onClick = {},
            )
            Spacer(Modifier.width(10.dp))
            OsSecondaryButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsTextButton(text = stringResource(R.string.os_gallery_button_text), onClick = {})
            Spacer(Modifier.width(10.dp))
            OsTextButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = OsIcons.Search,
                contentDescription = stringResource(R.string.os_gallery_cd_search),
                onClick = {},
            )
            OsIconButton(
                icon = OsIcons.Add,
                contentDescription = stringResource(R.string.os_gallery_cd_add),
                onClick = {},
            )
            OsIconButton(
                icon = OsIcons.Rotate,
                contentDescription = stringResource(R.string.os_gallery_cd_refresh),
                onClick = {},
            )
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_close,
                ),
                onClick = {},
            )
            OsIconButton(
                icon = OsIcons.Delete,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_delete,
                ),
                onClick = {},
            )
            OsIconButton(
                icon = OsIcons.Check,
                contentDescription = disabled,
                enabled = false,
                onClick = {},
            )
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsChip(
                text = stringResource(R.string.os_gallery_selected),
                selected = true,
                onClick = {},
            )
            Spacer(Modifier.width(8.dp))
            OsChip(
                text = stringResource(R.string.os_gallery_unselected),
                selected = false,
                onClick = {},
            )
        }
    }
}

/** List rows and dividers. */
@Composable
private fun RowsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_rows))
    OsListRow(
        title = stringResource(R.string.os_gallery_row_title_only),
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsListRow(
        title = stringResource(R.string.os_gallery_row_title_subtitle),
        subtitle = stringResource(R.string.os_gallery_row_subtitle),
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsListRow(
        title = stringResource(R.string.os_gallery_row_clickable),
        subtitle = stringResource(R.string.os_gallery_row_chevron),
        onClick = {},
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_on),
        subtitle = stringResource(R.string.os_gallery_row_switch_subtitle),
        checked = true,
        onCheckedChange = {},
    )
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_off),
        checked = false,
        onCheckedChange = {},
    )
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_disabled),
        checked = true,
        enabled = false,
        onCheckedChange = {},
    )
}

/** Banners, empty state and the countdown ring. */
@Composable
private fun FeedbackSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_feedback))
    OsBanner(
        visible = true,
        modifier = Modifier.padding(horizontal = 20.dp),
    ) {
        Text(
            text = stringResource(R.string.os_gallery_banner),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
        )
    }
    OsGap(1)
    OsEmptyState(
        title = stringResource(R.string.os_gallery_empty_title),
        message = stringResource(R.string.os_gallery_empty_message),
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountdownRing(progress = 0.25f)
        Spacer(Modifier.width(16.dp))
        CountdownRing(progress = 0.75f)
    }
}

/** The Scan orb and the dock slot. */
@Composable
private fun OrbSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_orb))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScanOrb(
            onClick = {},
            contentDescription = stringResource(R.string.cd_scan_orb),
        )
    }
}
