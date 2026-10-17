// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.graphics.Bitmap
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.designsystem.R as DesignR
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.engine.signature.InkStroke
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.engine.signature.StrokePoint
import app.openscanner.engine.signature.StrokeStyle
import app.openscanner.feature.signature.impl.R as SignatureR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** The panel that lists the library and places a signature on the page being read. */
@Composable
internal fun SignatureLibrarySheet(
    state: SignatureOverlayState,
    context: ViewerOverlayContext,
    onAction: (SignatureOverlayAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val page = context.pageSize(context.currentPage)
    GlassSurface(
        state = context.glass,
        modifier = modifier.fillMaxWidth().heightIn(max = SHEET_MAX_HEIGHT).padding(SHEET_INSET),
        shape = SHEET_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(SHEET_PADDING)) {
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
            if (state.library.isEmpty()) {
                OsEmptyState(
                    title = stringResource(SignatureR.string.os_feature_signature_impl_empty_title),
                    message = stringResource(SignatureR.string.os_feature_signature_impl_empty_message),
                    icon = OsIcons.Edit,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(state.library, key = { it.id }) { entry ->
                        LibraryRow(
                            entry = entry,
                            picture = state.pictures[entry.id],
                            canPlace = page != null,
                            onPlace = {
                                if (page != null) {
                                    onAction(
                                        SignatureOverlayAction.Place(
                                            assetId = entry.id,
                                            page = context.currentPage,
                                            pageWidthPt = page.width,
                                            pageHeightPt = page.height,
                                        ),
                                    )
                                }
                            },
                            onRemove = { onAction(SignatureOverlayAction.RemoveFromLibrary(entry.id)) },
                        )
                    }
                }
            }
            OsSecondaryButton(
                text = stringResource(SignatureR.string.os_feature_signature_impl_new),
                onClick = { onAction(SignatureOverlayAction.OpenSheet(SignatureSheet.CREATE)) },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun LibraryRow(
    entry: SignatureAssetRecord,
    picture: Bitmap?,
    canPlace: Boolean,
    onPlace: () -> Unit,
    onRemove: () -> Unit,
) {
    val kind = kindLabel(SignatureKind.fromName(entry.kind))
    val made = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.createdAt))
    val description = stringResource(SignatureR.string.os_feature_signature_impl_entry_description, kind, made)
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = description },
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
        Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(text = kind, style = AppType.metadata, color = OsTheme.colors.ink)
            Text(text = made, style = AppType.metadata, color = OsTheme.colors.inkMuted)
        }
        OsSecondaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_place_entry),
            onClick = onPlace,
            enabled = canPlace && picture != null,
        )
        OsIconButton(
            icon = OsIcons.Delete,
            contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_remove_entry),
            onClick = onRemove,
        )
    }
}

/** The tabs of the maker: each way of making a signature. */
private enum class MakerTab { DRAW, TYPE, CAMERA, IMPORT }

/** The maker panel: draw, type, photograph or import a signature, and keep it in the library. */
@Composable
internal fun SignatureMakerSheet(
    state: SignatureOverlayState,
    onAction: (SignatureOverlayAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    var kind by remember { mutableStateOf(SignatureKind.SIGNATURE) }
    var tab by remember { mutableStateOf(MakerTab.DRAW) }
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().heightIn(max = SHEET_MAX_HEIGHT).padding(SHEET_INSET),
        shape = SHEET_SHAPE,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(SHEET_PADDING).verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_new),
                    style = AppType.sectionHeader,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(SignatureR.string.os_feature_signature_impl_close),
                    onClick = { onAction(SignatureOverlayAction.OpenSheet(SignatureSheet.LIBRARY)) },
                )
            }
            OsSegmentedControl(
                options = listOf(SignatureKind.SIGNATURE, SignatureKind.INITIALS),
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
            when (tab) {
                MakerTab.DRAW -> DrawPad(kind = kind, onAction = onAction)
                MakerTab.TYPE -> TypeTab(kind = kind, onAction = onAction)
                MakerTab.CAMERA -> CameraTab(kind = kind, onAction = onAction)
                MakerTab.IMPORT -> ImportTab(kind = kind, onAction = onAction)
            }
            if (state.notice == SignatureNotice.SAVED) {
                Text(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_saved),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** The pad a signature is drawn on. Points are kept in dp so the pen's width does not depend on the screen's density. */
@Composable
private fun DrawPad(
    kind: SignatureKind,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    val density = LocalDensity.current
    val unit = density.density
    val strokes = remember { mutableStateListOf<List<StrokePoint>>() }
    val ink = Color(StrokeStyle.DEFAULT_INK or OPAQUE_ALPHA)
    val padDescription = stringResource(SignatureR.string.os_feature_signature_impl_draw_pad_description)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(PAD_HEIGHT)
            .background(OsTheme.colors.surfaceRaised, RoundedCornerShape(PAD_RADIUS))
            .semantics { contentDescription = padDescription }
            .pointerInput(Unit) {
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
            },
    ) {
        val scale = unit
        val width = with(density) { PEN_WIDTH.toPx() }
        for (stroke in strokes) {
            val path = Path()
            stroke.forEachIndexed { index, point ->
                val x = point.x * scale
                val y = point.y * scale
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (stroke.size == 1) {
                path.lineTo(stroke[0].x * scale + 0.5f, stroke[0].y * scale)
            }
            drawPath(
                path = path,
                color = ink,
                style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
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
            text = stringResource(SignatureR.string.os_feature_signature_impl_clear),
            onClick = { strokes.clear() },
            enabled = strokes.isNotEmpty(),
        )
        OsPrimaryButton(
            text = stringResource(SignatureR.string.os_feature_signature_impl_save),
            onClick = {
                val drawn = strokes.map { InkStroke(it.toList()) }
                strokes.clear()
                onAction(SignatureOverlayAction.CreateFromStrokes(kind, drawn))
            },
            enabled = strokes.isNotEmpty(),
        )
    }
}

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

/** A typed name, slanted, in the bundled Mona Sans with a preview before it is kept. */
@Composable
private fun TypeTab(
    kind: SignatureKind,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    val typeface = remember(context) {
        ResourcesCompat.getFont(context, DesignR.font.mona_sans_variable) ?: Typeface.DEFAULT
    }
    val typed = remember(text, typeface) {
        SignatureImaging.typedSignature(text, typeface, StrokeStyle.DEFAULT_INK, TYPED_SIZE_PX)
    }
    val preview = remember(typed) { typed?.let { SignatureImaging.toBitmap(it) } }
    val previewDescription = stringResource(SignatureR.string.os_feature_signature_impl_type_preview_description)
    OsTextField(
        value = text,
        onValueChange = { text = it },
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
    OsPrimaryButton(
        text = stringResource(SignatureR.string.os_feature_signature_impl_save),
        onClick = {
            val signature = typed ?: return@OsPrimaryButton
            text = ""
            onAction(SignatureOverlayAction.CreateFromRendered(kind, signature))
        },
        enabled = typed != null,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** Takes a photo of the signature with the system camera. The photo is written into the app's own cache, shared through the app's provider. */
@Composable
private fun CameraTab(
    kind: SignatureKind,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = pending
        pending = null
        if (saved && file != null) onAction(SignatureOverlayAction.CreateFromPicture(kind, file))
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
            pending = file
            val uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, file)
            camera.launch(uri)
        },
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** Chooses a picture of the signature from the gallery, through the system picker: the app reads only the picture chosen. */
@Composable
private fun ImportTab(
    kind: SignatureKind,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val file = newPictureFile(context.cacheDir)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                onAction(SignatureOverlayAction.CreateFromPicture(kind, file))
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
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** A file for one captured or imported picture, in the cache folder the app's provider shares (`export/`). */
private fun newPictureFile(cacheDir: File): File {
    val folder = File(cacheDir, CAPTURE_FOLDER).apply { mkdirs() }
    return File(folder, "signature-${System.nanoTime()}.jpg")
}

@Composable
private fun kindLabel(kind: SignatureKind): String = when (kind) {
    SignatureKind.SIGNATURE -> stringResource(SignatureR.string.os_feature_signature_impl_kind_signature)
    SignatureKind.INITIALS -> stringResource(SignatureR.string.os_feature_signature_impl_kind_initials)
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
private val SHEET_PADDING = androidx.compose.foundation.layout.PaddingValues(16.dp)
private val SHEET_SHAPE = RoundedCornerShape(OsTheme.shape.panel)
private val PAD_HEIGHT = 160.dp
private val PAD_RADIUS = 12.dp
private val PREVIEW_HEIGHT = 96.dp
private val THUMB_WIDTH = 96.dp
private val THUMB_HEIGHT = 48.dp
private val PEN_WIDTH = 2.5.dp
private const val TYPED_SIZE_PX = 72f
private const val MEDIUM_PRESSURE = 0.5f
private const val OPAQUE_ALPHA = 0xFF000000.toInt()
private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
private const val CAPTURE_FOLDER = "export/signatures"
