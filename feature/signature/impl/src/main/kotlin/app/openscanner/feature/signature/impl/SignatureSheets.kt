// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import app.openscanner.core.common.OsDates
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.designsystem.R as DesignR
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.engine.signature.InkStroke
import app.openscanner.engine.signature.SignatureBitmap
import app.openscanner.engine.signature.SignatureColours
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.engine.signature.StrokePoint
import app.openscanner.engine.signature.StrokeRenderer
import app.openscanner.engine.signature.StrokeStyle
import app.openscanner.feature.signature.impl.R as SignatureR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The panel that lists the library and places a signature on the page being read (M3 3.4, FR-SIG-002 and FR-SIG-003).
 *
 * Placing goes through [confirmThen], which asks the app lock first when the setting asks for it. A rename replaces the list with a
 * small form for the entry, so the list keeps its layout.
 */
@Composable
internal fun SignatureLibrarySheet(
    state: SignatureOverlayState,
    context: ViewerOverlayContext,
    onAction: (SignatureOverlayAction) -> Unit,
    confirmThen: (SignatureOverlayAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val page = context.pageSize(context.currentPage)
    // The entry being renamed or removed is kept by its id, so a rotation keeps the open form and the name typed in it (R11c-006).
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    // Removing a library entry takes its placements out of every document, so it is asked for first, with the count across all of them (A12c-033).
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    val renaming = state.library.firstOrNull { it.id == renamingId }
    val removing = state.library.firstOrNull { it.id == removingId }
    GlassSurface(
        state = context.glass,
        modifier = modifier.fillMaxWidth().heightIn(max = SHEET_MAX_HEIGHT).padding(SHEET_INSET),
        shape = SHEET_SHAPE,
    ) {
        removing?.let { entry ->
            val uses = state.placementUses[entry.id] ?: 0
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                // A signature is made without a name (the saver keeps an empty label), so the title names it by its kind (R11c-007).
                Text(
                    text = stringResource(
                        SignatureR.string.os_feature_signature_impl_remove_signature_title,
                        entry.label.ifBlank { kindLabel(SignatureKind.fromName(entry.kind)) },
                    ),
                    style = AppType.sectionHeader,
                    color = OsTheme.colors.ink,
                )
                Text(
                    text = if (uses == 0) {
                        stringResource(SignatureR.string.os_feature_signature_impl_remove_signature_none)
                    } else {
                        pluralStringResource(SignatureR.plurals.os_feature_signature_impl_remove_signature_body, uses, uses)
                    },
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                )
                Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OsSecondaryButton(
                        text = stringResource(SignatureR.string.os_feature_signature_impl_cancel),
                        onClick = { removingId = null },
                    )
                    OsPrimaryButton(
                        text = stringResource(SignatureR.string.os_feature_signature_impl_remove_signature_yes),
                        onClick = {
                            onAction(SignatureOverlayAction.RemoveFromLibrary(entry.id))
                            removingId = null
                        },
                    )
                }
            }
        }
        Column(modifier = Modifier.fillMaxWidth().padding(SHEET_PADDING).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_library_title),
                    style = AppType.sectionHeader,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_close),
                    onClick = { onAction(SignatureOverlayAction.CloseSheet) },
                )
            }
            // The maker comes back here after Save, so "Saved to the library" is said here; the bar that says the rest is hidden.
            state.notice?.let { notice -> NoticeLine(notice = notice, onAction = onAction) }
            val editing = renaming
            if (editing != null) {
                RenameForm(
                    entry = editing,
                    onSave = { label ->
                        onAction(SignatureOverlayAction.Rename(editing.id, label))
                        renamingId = null
                    },
                    onCancel = { renamingId = null },
                )
            } else {
                // Said where a signature is placed: it is a picture on the page, not a digital signature that a PDF reader can check (A12a-012).
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_not_digital),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (state.library.isEmpty()) {
                    OsEmptyState(
                        title = stringResource(SignatureR.string.os_feature_signature_impl_empty_title),
                        message = stringResource(SignatureR.string.os_feature_signature_impl_empty_message),
                        icon = OsIcons.Edit,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        for (entry in state.library) {
                            LibraryRow(
                                entry = entry,
                                picture = state.pictures[entry.id],
                                canPlace = page != null,
                                onPlace = {
                                    if (page != null) {
                                        confirmThen(
                                            SignatureOverlayAction.Place(
                                                assetId = entry.id,
                                                page = context.currentPage,
                                                pageWidthPt = page.width,
                                                pageHeightPt = page.height,
                                            ),
                                        )
                                    }
                                },
                                onRename = { renamingId = entry.id },
                                onRemove = { removingId = entry.id },
                            )
                        }
                    }
                }
                OsSecondaryButton(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_new),
                    onClick = { onAction(SignatureOverlayAction.OpenSheet(SignatureSheet.CREATE)) },
                    modifier = Modifier.padding(top = 8.dp),
                )
                DateStampSection(
                    state = state,
                    page = page?.let { context.currentPage to it },
                    onAction = onAction,
                    confirmThen = confirmThen,
                )
                ConfirmSetting(state = state, onAction = onAction)
            }
        }
    }
}

@Composable
private fun LibraryRow(
    entry: SignatureAssetRecord,
    picture: Bitmap?,
    canPlace: Boolean,
    onPlace: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
) {
    val kind = kindLabel(SignatureKind.fromName(entry.kind))
    val made = OsDates.date(OsDates.at(entry.createdAt).toLocalDate())
    val name = entry.label.ifBlank { kind }
    val description = stringResource(SignatureR.string.os_feature_signature_impl_entry_description, name, made)
    // The picture and its name on one line, the actions on the next. In one row, the thumbnail, "Place on this page" and two icon
    // buttons took more than a 360 dp sheet has, so the name was squeezed to nothing and the last button was pushed out of reach.
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(width = THUMB_WIDTH, height = THUMB_HEIGHT),
                contentAlignment = Alignment.Center,
            ) {
                if (picture != null) {
                    Image(
                        bitmap = picture.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                Text(text = name, style = AppType.metadata, color = OsTheme.colors.ink)
                Text(text = made, style = AppType.metadata, color = OsTheme.colors.inkMuted)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsSecondaryButton(
                text = stringResource(SignatureR.string.os_feature_signature_impl_place_entry),
                onClick = onPlace,
                enabled = canPlace && picture != null,
                modifier = Modifier.weight(1f, fill = false),
            )
            OsIconButton(
                icon = OsIcons.Edit,
                contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_rename),
                onClick = onRename,
            )
            OsIconButton(
                icon = OsIcons.Delete,
                contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_remove_entry),
                onClick = onRemove,
            )
        }
    }
}

/** The form that renames a library entry: a name, saved or dropped. */
@Composable
private fun RenameForm(
    entry: SignatureAssetRecord,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    // Kept across a rotation, so the name being typed is not reset to the entry's old label (R11c-006).
    var label by rememberSaveable(entry.id) { mutableStateOf(entry.label) }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        OsTextField(
            value = label,
            onValueChange = { label = it },
            label = stringResource(SignatureR.string.os_feature_signature_impl_rename_label),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OsSecondaryButton(
                text = stringResource(SignatureR.string.os_feature_signature_impl_cancel),
                onClick = onCancel,
            )
            OsPrimaryButton(
                text = stringResource(SignatureR.string.os_feature_signature_impl_rename_save),
                onClick = { onSave(label.trim()) },
            )
        }
    }
}

/** The confirmation switch (FR-SIG-002). Off and unavailable while the app lock is not set: there is then nothing to confirm with. */
@Composable
private fun ConfirmSetting(
    state: SignatureOverlayState,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    OsSwitchRow(
        title = stringResource(SignatureR.string.os_feature_signature_impl_confirm_switch),
        checked = state.confirmBeforeUse && state.confirmAvailable,
        onCheckedChange = { onAction(SignatureOverlayAction.SetConfirmBeforeUse(it)) },
        subtitle = stringResource(
            if (state.confirmAvailable) {
                SignatureR.string.os_feature_signature_impl_confirm_switch_hint
            } else {
                SignatureR.string.os_feature_signature_impl_confirm_switch_unavailable
            },
        ),
        enabled = state.confirmAvailable,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/**
 * The date stamp: the person picks a format, and today's date is placed as text in it on the page being read (FR-SIG-003).
 * The format is kept as the setting, so the next stamp starts with it.
 */
@Composable
private fun DateStampSection(
    state: SignatureOverlayState,
    page: Pair<Int, app.openscanner.core.ui.viewer.ViewerPageSize>?,
    onAction: (SignatureOverlayAction) -> Unit,
    confirmThen: (SignatureOverlayAction) -> Unit,
) {
    val now = remember { System.currentTimeMillis() }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
            text = stringResource(SignatureR.string.os_feature_signature_impl_date_title),
            style = AppType.sectionHeader,
            color = OsTheme.colors.ink,
        )
        // Wrapping chips rather than one segmented row: five formats do not fit a phone's width on one line (A12c-036).
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (option in DateStampFormat.entries) {
                OsChip(
                    text = option.format(now),
                    selected = state.dateFormat == option,
                    onClick = { onAction(SignatureOverlayAction.SetDateFormat(option)) },
                )
            }
        }
        OsSecondaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_date_place),
            onClick = {
                if (page != null) {
                    confirmThen(
                        SignatureOverlayAction.PlaceDate(
                            page = page.first,
                            pageWidthPt = page.second.width,
                            pageHeightPt = page.second.height,
                            format = state.dateFormat,
                        ),
                    )
                }
            },
            enabled = page != null,
        )
    }
}

/** The bar's colour row for the selected placement: the inks it can be set in, or the colour it was made in (FR-SIG-003). */
@Composable
internal fun ColourRow(
    current: Int?,
    onPick: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(SignatureR.string.os_feature_signature_impl_colour_title),
            style = AppType.metadata,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.padding(end = 8.dp),
        )
        SwatchChoice(
            label = stringResource(SignatureR.string.os_feature_signature_impl_colour_keep),
            rgb = null,
            selected = current == null,
            onPick = onPick,
        )
        for (rgb in SignatureColours.ALL) {
            SwatchChoice(
                label = swatchName(rgb),
                rgb = rgb,
                selected = current == rgb,
                onPick = onPick,
            )
        }
    }
}

@Composable
private fun SwatchChoice(
    label: String,
    rgb: Int?,
    selected: Boolean,
    onPick: (Int?) -> Unit,
) {
    val ring = if (selected) OsTheme.colors.accent else OsTheme.colors.outline
    Box(
        modifier = Modifier
            .size(TOUCH_TARGET)
            // One choice of several, so a screen reader hears which ink is picked, not only its name (a11y).
            .semantics {
                contentDescription = label
                role = Role.RadioButton
                this.selected = selected
            }
            .clickable { onPick(rgb) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SWATCH_SIZE)
                .clip(CircleShape)
                .background(if (rgb == null) OsTheme.colors.inkFaint else Color(rgb or OPAQUE_ALPHA))
                .border(if (selected) SWATCH_RING else 0.dp, ring, CircleShape),
        )
    }
}

@Composable
private fun swatchName(rgb: Int): String = when (rgb) {
    SignatureColours.NAVY -> stringResource(SignatureR.string.os_feature_signature_impl_colour_navy)
    SignatureColours.BLUE -> stringResource(SignatureR.string.os_feature_signature_impl_colour_blue)
    SignatureColours.BLACK -> stringResource(SignatureR.string.os_feature_signature_impl_colour_black)
    else -> stringResource(SignatureR.string.os_feature_signature_impl_colour_red)
}

/** The maker's tabs: each way of making a signature. */
private enum class MakerTab { DRAW, TYPE, CAMERA, IMPORT }

/**
 * The maker panel over the viewer: draw, type, photograph or import a signature, and keep it in the library. The tabs hand what was made to
 * the layer's ViewModel as an action; the stand-alone maker ([StandaloneSignatureMaker]) uses the same tabs and keeps it itself.
 */
@Composable
internal fun SignatureMakerSheet(
    state: SignatureOverlayState,
    onAction: (SignatureOverlayAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    // Saved, so a rotation keeps the kind and the tab the person chose.
    var kind by rememberSaveable { mutableStateOf(SignatureKind.SIGNATURE) }
    var tab by rememberSaveable { mutableStateOf(MakerTab.DRAW) }
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().heightIn(max = SHEET_MAX_HEIGHT).padding(SHEET_INSET),
        shape = SHEET_SHAPE,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(SHEET_PADDING).verticalScroll(rememberScrollState()),
        ) {
            // One way back, on the left: the maker returns to the library it was opened from (R.14d2).
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_back_to_library),
                    onClick = { onAction(SignatureOverlayAction.OpenSheet(SignatureSheet.LIBRARY)) },
                )
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_new),
                    style = AppType.sectionHeader,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
            }
            OsSegmentedControl(
                options = listOf(SignatureKind.SIGNATURE, SignatureKind.INITIALS, SignatureKind.STAMP),
                selected = kind,
                onSelect = { kind = it },
                label = { option -> kindLabel(option) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            OsSegmentedControl(
                options = MakerTab.entries,
                selected = tab,
                onSelect = { tab = it },
                label = { option -> tabLabel(option) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            val make: (MakerInput) -> Unit = { input -> onAction(createActionOf(kind, input)) }
            val notify: (SignatureNotice) -> Unit = { notice -> onAction(SignatureOverlayAction.Notify(notice)) }
            // While a signature is being cleaned and kept, nothing else can be saved: one tap keeps one entry.
            val ready = !state.making
            when (tab) {
                MakerTab.DRAW -> DrawPad(onMake = make, enabled = ready)
                MakerTab.TYPE -> TypeTab(kind = kind, onMake = make, enabled = ready)
                MakerTab.CAMERA -> CameraTab(onMake = make, onProblem = notify, enabled = ready)
                MakerTab.IMPORT -> ImportTab(onMake = make, onProblem = notify, enabled = ready)
            }
            // What came of Save is said here, under the tab: with the maker open the bar is hidden, so "No ink was found" and "That
            // picture could not be read" were never shown and a failed photo looked like nothing happened.
            if (state.making) {
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_making),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            state.notice?.let { notice -> NoticeLine(notice = notice, onAction = onAction, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** The layer's action for what a maker tab made. */
private fun createActionOf(kind: SignatureKind, input: MakerInput): SignatureOverlayAction = when (input) {
    is MakerInput.Drawn -> SignatureOverlayAction.CreateFromStrokes(kind, input.strokes)
    is MakerInput.Typed -> SignatureOverlayAction.CreateFromRendered(kind, input.signature)
    is MakerInput.Picture -> SignatureOverlayAction.CreateFromPicture(kind, input.file)
}

/**
 * The pad a signature is drawn on. Points are kept in dp so the pen's width does not depend on the screen's density. Save is off while
 * [enabled] is false (a signature being kept).
 */
@Composable
internal fun DrawPad(
    onMake: (MakerInput) -> Unit,
    enabled: Boolean = true,
) {
    val density = LocalDensity.current
    val unit = density.density
    // Saved, so a rotation keeps the drawing that is not yet kept.
    val strokes = rememberSaveable(saver = PadStrokesSaver) { mutableStateListOf<List<StrokePoint>>() }
    val ink = OsTheme.colors.ink
    val padDescription = stringResource(SignatureR.string.os_feature_signature_impl_draw_pad_description)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(PAD_HEIGHT)
            .background(OsTheme.colors.surfaceRaised, RoundedCornerShape(PAD_RADIUS))
            .semantics { contentDescription = padDescription }
            // Keyed on the density, so a change of screen density (a rotation to another display) does not keep the old unit (points in dp).
            .pointerInput(unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        strokes.add(listOf(pointAt(offset, pressure = null, unitPx = unit)))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val last = strokes.lastIndex
                        if (last >= 0) {
                            strokes[last] = strokes[last] + pointAt(change.position, change.pressure, unitPx = unit)
                        }
                    },
                )
            }
            .pointerInput(unit) {
                // A tap is a stroke of one point: the dot of an "i" or a full stop. A drag does not start one, so this is what draws it.
                detectTapGestures(
                    onTap = { offset -> strokes.add(listOf(pointAt(offset, pressure = null, unitPx = unit))) },
                )
            },
    ) {
        // Each stretch of a stroke is drawn at the width the engine gives it, so the pad shows the pressure and speed the saved mark will
        // have (A12-007). The curve is the engine's own, so the preview and the saved picture are the same line. The pen is the saved
        // mark's own width (SignatureCapture keeps the drawn strokes in the same style): a thinner pad line here was not what was saved.
        for (stroke in strokes) {
            val samples = StrokeRenderer.outline(InkStroke(stroke.toList()), StrokeStyle(baseWidthPx = StrokeStyle.DEFAULT_BASE_WIDTH_PX))
            if (samples.size == 1) {
                drawCircle(color = ink, radius = samples[0].width * unit / 2f, center = Offset(samples[0].x * unit, samples[0].y * unit))
            }
            for (index in 0 until samples.lastIndex) {
                val from = samples[index]
                val to = samples[index + 1]
                drawLine(
                    color = ink,
                    start = Offset(from.x * unit, from.y * unit),
                    end = Offset(to.x * unit, to.y * unit),
                    strokeWidth = (from.width + to.width) / 2f * unit,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
    Text(
        text = stringResource(SignatureR.string.os_feature_signature_impl_draw_hint),
        style = AppType.metadata,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(top = 6.dp),
    )
    Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OsSecondaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_undo),
            onClick = { strokes.removeAt(strokes.lastIndex) },
            enabled = strokes.isNotEmpty() && enabled,
        )
        OsSecondaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_clear),
            onClick = { strokes.clear() },
            enabled = strokes.isNotEmpty() && enabled,
        )
        OsPrimaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_save),
            onClick = {
                // The drawing stays until the signature is kept: a refused Save says so and leaves the pad as it was. A kept one leaves
                // this pad (the sheet or the Fill and sign step changes), so nothing is drawn twice.
                onMake(MakerInput.Drawn(strokes.map { InkStroke(it.toList()) }))
            },
            enabled = strokes.isNotEmpty() && enabled,
        )
    }
}


/** How long a single tap is drawn, in pixels: a dot of the pen's width, so an "i" or a full stop shows. */
/** A point of the pad in dp, timed for the pen's speed. A pen with no pressure reading is taken as a medium press. */
private fun pointAt(position: Offset, pressure: Float?, unitPx: Float): StrokePoint {
    val level = if (pressure == null || pressure <= 0f) MEDIUM_PRESSURE else pressure.coerceAtMost(1f)
    return StrokePoint(
        x = position.x / unitPx,
        y = position.y / unitPx,
        pressure = level,
        timeMs = System.currentTimeMillis(),
    )
}

/**
 * A typed name, in one of the bundled faces, with a preview before it is kept. A stamp is the same text in a frame (FR-SIG-001).
 */
@Composable
internal fun TypeTab(
    kind: SignatureKind,
    onMake: (MakerInput) -> Unit,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    // Saved, so a rotation keeps the name and the face, as the pad keeps its drawing.
    var text by rememberSaveable { mutableStateOf("") }
    var face by rememberSaveable { mutableStateOf(TypedFace.DEFAULT) }
    val typeface = remember(context, face) {
        ResourcesCompat.getFont(context, fontResourceOf(face)) ?: Typeface.DEFAULT
    }
    // The name is rasterised and cut down to its ink on the default dispatcher, once per change, so a keystroke never waits on it.
    val framed = kind == SignatureKind.STAMP
    val typed by produceState<TypedPreview?>(initialValue = null, text, typeface, face, kind) {
        val made = withContext(Dispatchers.Default) {
            SignatureImaging.typedSignature(
                text = text,
                typeface = typeface,
                colour = StrokeStyle.DEFAULT_INK,
                sizePx = TYPED_SIZE_PX,
                skew = face.skew,
                framed = framed,
            )
        }
        value = TypedPreview(text = text, face = face, framed = framed, signature = made)
    }
    // Only a preview made from the name, face and frame the field shows now is kept or saved: a preview still being made for an
    // earlier keystroke would otherwise be the signature a quick Save keeps (R11c-008).
    val current = typed?.takeIf { it.text == text && it.face == face && it.framed == framed }?.signature
    val preview = remember(current) { current?.let { SignatureImaging.toBitmap(it) } }
    val previewDescription = stringResource(SignatureR.string.os_feature_signature_impl_type_preview_description)
    OsSegmentedControl(
        options = TypedFace.entries,
        selected = face,
        onSelect = { face = it },
        label = { option -> faceLabel(option) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
    OsTextField(
        value = text,
        onValueChange = { text = it.take(MAX_NAME_CHARS) },
        label = stringResource(SignatureR.string.os_feature_signature_impl_type_label),
        modifier = Modifier.fillMaxWidth(),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(PREVIEW_HEIGHT)
            .padding(top = 8.dp)
            .background(OsTheme.colors.surfaceRaised, RoundedCornerShape(PAD_RADIUS))
            .semantics { contentDescription = previewDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null) {
            Image(bitmap = preview.asImageBitmap(), contentDescription = null, modifier = Modifier.padding(8.dp))
        }
    }
    if (kind == SignatureKind.STAMP) {
        Text(
            text = stringResource(SignatureR.string.os_feature_signature_impl_stamp_message),
            style = AppType.metadata,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    OsPrimaryButton(
        text = stringResource(SignatureR.string.os_feature_signature_impl_save),
        onClick = {
            // The name stays in the field until it is kept, so a refused Save leaves it there to try again.
            val signature = current ?: return@OsPrimaryButton
            onMake(MakerInput.Typed(signature))
        },
        enabled = current != null && enabled,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** A typed name's preview with the name, face and frame it was made from; null signature when the name is blank. */
private data class TypedPreview(
    val text: String,
    val face: TypedFace,
    val framed: Boolean,
    val signature: SignatureBitmap?,
)

/** Takes a photo of the signature with the system camera. The photo is written into the app's own cache, shared through the app's provider. */
@Composable
private fun CameraTab(
    onMake: (MakerInput) -> Unit,
    onProblem: (SignatureNotice) -> Unit,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The path is kept, not the File, so the photo is still known after the process is killed while the camera is open.
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = pendingPath
        pendingPath = null
        if (path == null) return@rememberLauncherForActivityResult
        if (saved) {
            onMake(MakerInput.Picture(File(path)))
        } else {
            // A cancelled camera can still have opened the file; an empty or half-written photo is not left in the cache.
            scope.launch { withContext(Dispatchers.IO) { File(path).delete() } }
        }
    }
    Text(
        text = stringResource(SignatureR.string.os_feature_signature_impl_camera_message),
        style = AppType.metadata,
        color = OsTheme.colors.inkMuted,
    )
    OsPrimaryButton(
        text = stringResource(SignatureR.string.os_feature_signature_impl_camera_take),
        onClick = {
            val file = newPictureFile(context.cacheDir)
            pendingPath = file.absolutePath
            val uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, file)
            try {
                camera.launch(uri)
            } catch (missing: ActivityNotFoundException) {
                // A phone with no camera app (some work profiles remove it): said in place, not a crash.
                pendingPath = null
                onProblem(SignatureNotice.NO_CAMERA)
            }
        },
        enabled = enabled,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** Chooses a picture of the signature from the gallery, through the system picker: the app reads only the picture chosen. */
@Composable
private fun ImportTab(
    onMake: (MakerInput) -> Unit,
    onProblem: (SignatureNotice) -> Unit,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val file = newPictureFile(context.cacheDir)
                // The picture is copied into the cache for the importer. A provider that refuses it, or a copy that fails half-way,
                // is an unreadable picture: said in place rather than ending the app, and the partial copy is not left behind.
                val copied = withContext(Dispatchers.IO) {
                    val ok = try {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            file.outputStream().use { output -> input.copyTo(output) }
                        }
                        bytes != null
                    } catch (failure: IOException) {
                        false
                    } catch (refused: SecurityException) {
                        false
                    }
                    if (!ok) file.delete()
                    ok
                }
                if (copied) onMake(MakerInput.Picture(file)) else onProblem(SignatureNotice.UNREADABLE)
            }
        }
    }
    Text(
        text = stringResource(SignatureR.string.os_feature_signature_impl_import_message),
        style = AppType.metadata,
        color = OsTheme.colors.inkMuted,
    )
    OsPrimaryButton(
        text = stringResource(SignatureR.string.os_feature_signature_impl_import_choose),
        onClick = {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        enabled = enabled,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** A file for one captured or imported picture, in the cache folder the app's provider shares (`export/`). */
private fun newPictureFile(cacheDir: File): File {
    val folder = File(cacheDir, CAPTURE_FOLDER).apply { mkdirs() }
    return File(folder, "signature-${System.nanoTime()}.jpg")
}

/**
 * The pad's strokes kept across a rotation: one array per stroke, four numbers a sample (x, y, pressure and time).
 * Time is kept as a double, since a time in milliseconds since the epoch does not fit a float exactly.
 */
private val PadStrokesSaver: Saver<SnapshotStateList<List<StrokePoint>>, ArrayList<DoubleArray>> = Saver(
    save = { strokes ->
        ArrayList(
            strokes.map { stroke ->
                DoubleArray(stroke.size * 4) { i ->
                    val point = stroke[i / 4]
                    when (i % 4) {
                        0 -> point.x.toDouble()
                        1 -> point.y.toDouble()
                        2 -> point.pressure.toDouble()
                        else -> point.timeMs.toDouble()
                    }
                }
            },
        )
    },
    restore = { saved ->
        mutableStateListOf<List<StrokePoint>>().apply {
            saved.forEach { values ->
                add(
                    List(values.size / 4) { i ->
                        StrokePoint(
                            x = values[i * 4].toFloat(),
                            y = values[i * 4 + 1].toFloat(),
                            pressure = values[i * 4 + 2].toFloat(),
                            timeMs = values[i * 4 + 3].toLong(),
                        )
                    },
                )
            }
        }
    },
)

@Composable
private fun kindLabel(kind: SignatureKind): String = when (kind) {
    SignatureKind.SIGNATURE -> stringResource(SignatureR.string.os_feature_signature_impl_kind_signature)
    SignatureKind.INITIALS -> stringResource(SignatureR.string.os_feature_signature_impl_kind_initials)
    SignatureKind.STAMP -> stringResource(SignatureR.string.os_feature_signature_impl_kind_stamp)
}

/** The bundled font resource of a typed face. */
private fun fontResourceOf(face: TypedFace): Int = when (face) {
    TypedFace.MONA_SANS -> DesignR.font.mona_sans_variable
    TypedFace.CAVEAT -> DesignR.font.caveat_variable
    TypedFace.DANCING_SCRIPT -> DesignR.font.dancing_script_variable
}

@Composable
private fun faceLabel(face: TypedFace): String = when (face) {
    TypedFace.MONA_SANS -> stringResource(SignatureR.string.os_feature_signature_impl_face_mona)
    TypedFace.CAVEAT -> stringResource(SignatureR.string.os_feature_signature_impl_face_caveat)
    TypedFace.DANCING_SCRIPT -> stringResource(SignatureR.string.os_feature_signature_impl_face_dancing)
}

@Composable
private fun tabLabel(tab: MakerTab): String = when (tab) {
    MakerTab.DRAW -> stringResource(SignatureR.string.os_feature_signature_impl_tab_draw)
    MakerTab.TYPE -> stringResource(SignatureR.string.os_feature_signature_impl_tab_type)
    MakerTab.CAMERA -> stringResource(SignatureR.string.os_feature_signature_impl_tab_camera)
    MakerTab.IMPORT -> stringResource(SignatureR.string.os_feature_signature_impl_tab_import)
}

private val SHEET_MAX_HEIGHT = 460.dp
private val SHEET_INSET = 12.dp
private val SHEET_PADDING = PaddingValues(16.dp)
// The theme's radius is read in composition, so the shape is a composable getter rather than a constant.
private val SHEET_SHAPE: RoundedCornerShape @Composable get() = RoundedCornerShape(OsTheme.shape.panel)
private val PAD_HEIGHT = 160.dp
private val PAD_RADIUS = 12.dp
private val PREVIEW_HEIGHT = 96.dp
private val THUMB_WIDTH = 96.dp
private val THUMB_HEIGHT = 48.dp
private val TOUCH_TARGET = 48.dp
private val SWATCH_SIZE = 24.dp
private val SWATCH_RING = 2.dp
private const val TYPED_SIZE_PX = 72f

/** The longest name a typed signature is made from. A name is a few words; a longer one only makes a wider bitmap to scan. */
private const val MAX_NAME_CHARS = 60
private const val MEDIUM_PRESSURE = 0.5f
private const val OPAQUE_ALPHA = 0xFF000000.toInt()
private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
private const val CAPTURE_FOLDER = "export/signatures"
