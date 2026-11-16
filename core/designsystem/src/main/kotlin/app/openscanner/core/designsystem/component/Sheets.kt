// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.R
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The one bottom sheet the app uses (Milestone R, phase R.1).
 *
 * Until R.1 every feature built its own `ModalBottomSheet` with its own container colour, padding and heading; this is
 * the shared replacement, and later phases move those sheets onto it. What it settles:
 *
 * - **Glass over paper.** A modal sheet lives in its own window, so there is nothing behind it for a blur to read: it
 *   draws the frosted glass tier (tint, grain, rim and the tilt light) over the theme's paper, which is what any
 *   glass looks like over a scrim. The look therefore does not change with the device's glass tier.
 * - **One header.** A drag handle, then an optional [title] in the sheet title style and an optional [subtitle] in
 *   muted ink. A sheet has no X: it closes by dragging down, a tap on the scrim or Back (the redesign's rule, "X only
 *   on sheets and dialogs", is about the sheet's *content*; the handle and Back already close it).
 * - **Insets.** The content stays clear of the status bar, the navigation bar and the keyboard (Material's sheet
 *   insets, `safeDrawing`), so a sheet's last button never sits under the system's gesture bar.
 * - **Scrim** in the theme's scrim colour.
 *
 * The content is a [ColumnScope] with 12 dp between parts and the board's 16 dp side inset already applied. It scrolls
 * under the handle and the title when it is taller than the window: a list of documents or folders that did not scroll
 * ran under the system's back and home buttons with its last rows out of reach (device pass D5-004).
 *
 * @param onDismiss called after a drag down, a scrim tap or Back. The caller hides the sheet by leaving it out.
 * @param dismissible false keeps a scrim tap and Back from closing it (a sheet mid-job); dragging is turned off too.
 * @param scrim false leaves what is behind the sheet undimmed: for a sheet whose controls change what is behind it (the page
 *   under Adjust), which must be seen in its own colours. A tap outside still closes the sheet.
 * @param scrollable false for a sheet that scrolls part of its content itself (a `verticalScroll` inside, with a footer
 *   that stays put): a scroll inside a scroll of the same direction is measured without a height limit, which Compose refuses.
 *   Such content must also give a direct child a `weight` only when this is false.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OsBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    dismissible: Boolean = true,
    scrollable: Boolean = true,
    scrim: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = OsTheme.colors
    val shape = RoundedCornerShape(topStart = SHEET_CORNER, topEnd = SHEET_CORNER)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        // Opens fully, never half-way: every sheet here is short, and a half-open sheet hides its own last button.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = dismissible,
        shape = shape,
        // The sheet's own surface is transparent: the glass below draws the fill, rim and light.
        containerColor = Color.Transparent,
        contentColor = colors.ink,
        tonalElevation = 0.dp,
        scrimColor = if (scrim) colors.scrim else Color.Transparent,
        dragHandle = null,
        // Positional: (dismiss on Back, dismiss on a scrim tap). The named form also matches the overload that takes a
        // secure-flag policy first, and positional arguments pick the two-Boolean constructor without ambiguity.
        properties = ModalBottomSheetProperties(dismissible, dismissible),
        // Material pads the sheet's content for the bottom and top insets outside our glass, and the sheet's own surface is
        // transparent, so a strip of bare scrim showed under the glass behind the system's back and home buttons (N1). The top
        // stays with Material; the bottom (navigation bar, keyboard, a bottom cutout) is padded inside the
        // glass below, so the glass runs to the screen's edge and the content still stops above the bar. The sides stay as Material
        // leaves them: a sheet is at most 640 dp wide and centred, clear of a navigation bar on the side of a phone held sideways.
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
    ) {
        OsSheetSurface(shape = shape) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(start = OsSpacing.md, end = OsSpacing.md, bottom = OsSpacing.xl),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
            ) {
                OsSheetHandle(Modifier.align(Alignment.CenterHorizontally))
                if (title != null) OsSheetTitle(title = title, subtitle = subtitle)
                if (scrollable) {
                    // At most the room left under the title, and no more than the content needs: a short sheet stays short. The
                    // bar and keyboard padding sits outside this scroll, so the last row scrolls up to above the keys, not under them.
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
                    ) { content() }
                } else {
                    content()
                }
            }
        }
    }
}

/**
 * A sheet's surface on its own: paper, then the frosted glass over it, rounded at the top. [OsBottomSheet] uses it;
 * a sheet that is not modal (the workbench's options sheet sits in the screen's own window and blurs the page) uses
 * `GlassSurface` directly instead.
 */
@Composable
fun OsSheetSurface(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(topStart = SHEET_CORNER, topEnd = SHEET_CORNER),
    content: @Composable () -> Unit,
) {
    val glass = rememberGlassState()
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OsTheme.colors.paper),
    ) {
        GlassSurface(
            state = glass,
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            tierOverride = GlassTier.FROSTED,
        ) { content() }
    }
}

/**
 * The drag handle: the board's 36 × 4 dp bar in faint ink, inside a 48 dp-tall strip so a finger finds it. TalkBack
 * hears what it does; Material's sheet gives the drag itself.
 */
@Composable
fun OsSheetHandle(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_core_designsystem_sheet_drag_handle)
    Box(
        modifier
            .padding(top = OsSpacing.xxs)
            .size(width = 48.dp, height = 20.dp)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(OsTheme.colors.inkFaint.copy(alpha = HANDLE_ALPHA)),
        )
    }
}

/**
 * A sheet's title (the board's `t-h2`: the title cut at 22) and an optional muted line under it. Used by
 * [OsBottomSheet] and by [ConfirmSheet], and by any sheet that draws its own header.
 */
@Composable
fun OsSheetTitle(title: String, modifier: Modifier = Modifier, subtitle: String? = null) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OsSpacing.xxs)) {
        Text(
            text = title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The board's sheet corner (`.bsheet`, 30 px): a touch rounder than a card, so a sheet reads as lifted. */
private val SHEET_CORNER = 28.dp

/** The handle is faint ink at about half strength (the board's `--ink4`). */
private const val HANDLE_ALPHA = 0.55f
