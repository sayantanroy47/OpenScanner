// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.sendto.RecentShareTarget
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.MessageContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The sheet's target when the person chose "Change" on the system share: the adjust step with no saved place behind it. */
private const val GENERIC_PLACE = ""

/** The size, in pixels, an app's icon is drawn at in "Recent". */
private const val ICON_PX = 48

/**
 * The share sheet (FR-SND-001, FR-SND-002; Milestone R, R.9 "Where to first", R.fix1 "two taps").
 *
 * It opens on "Where to?": the apps this app has shared to before, the saved places, and Save to phone and Print. Tapping a saved place
 * sends the file there at once, in the place's own format and size, and the sheet closes with an Undo snackbar. "Change", on a saved place,
 * opens its adjust step, where the format and size come from the place, and the one saffron action sends the file there. "Change", on the
 * line that says what the file will be, opens the same adjust step for the system share. Everything the sheet shows is a measurement: the
 * size is the artifact it built, or the queue's own estimate, never a guess.
 */
@Composable
fun ShareScreen(
    documentId: DocumentId,
    onDismiss: () -> Unit,
    /** Opens the recipe list for this document: the person picks a saved recipe and runs it on the shared file (FR-WFL-003). */
    onRunRecipe: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the system's chooser as soon as the default file is ready (the review's Share); the sheet stays behind it. */
    quick: Boolean = false,
) {
    val context = LocalContext.current
    val viewModel = osAssistedViewModel<ShareViewModel>(
        key = "share-${documentId.value}",
        extras = documentId.asShareCreationExtras(),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sendTargets = osViewModel<SendTargetsViewModel>(key = "send-targets")
    val placeState by sendTargets.state.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    // A saved place's send is queued at once: the sheet closes, and the snackbar offers Undo for as long as no worker has started it.
    val sendToPlace = rememberPlaceSender(documentId) { place, queued ->
        undoHost?.offerUndo(
            message = context.getString(
                if (queued.waits) R.string.os_feature_sendto_impl_waits_in_sending_for else R.string.os_feature_sendto_impl_queued_for,
                place.name,
            ),
            undoLabel = context.getString(R.string.os_feature_sendto_impl_undo),
            onUndo = {
                if (!sendTargets.undoQueued(queued.jobId)) {
                    undoHost?.show(context.getString(R.string.os_feature_sendto_impl_undo_started))
                }
            },
        )
        onDismiss()
    }

    val scope = rememberCoroutineScope()
    // The masked copy's name ends with the reader's word for "masked", which the view model has no context to read itself.
    val maskedSuffix = stringResource(R.string.os_feature_sendto_impl_masked_suffix)
    LaunchedEffect(maskedSuffix) { viewModel.onAction(ShareAction.SetMaskedSuffix(maskedSuffix)) }
    // A send's outcome ("Queued for X", "Already sent") is for the sheet it was asked from. It is cleared when that sheet closes, so the
    // next sheet does not show it again.
    DisposableEffect(Unit) { onDispose { sendTargets.dismissMessage() } }
    // Saving writes into a folder the person chose once: the picker returns a tree, the app keeps a persisted grant on it,
    // and every later save is one tap with no storage permission (FR-SND-002, M1 1.11-10).
    fun saveInto(folder: Uri) {
        val artifact = state.artifact ?: return
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                FolderSaver.save(artifact, SafFolderSink(context.contentResolver, folder))
            }
            viewModel.onAction(if (saved != null) ShareAction.Saved(saved) else ShareAction.ExportFailed("save_failed"))
        }
    }

    var quickDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(quick, state.artifact, state.estimating) {
        val artifact = state.artifact
        if (!quick || quickDone || artifact == null || state.estimating) return@LaunchedEffect
        quickDone = true
        val files = withContext(Dispatchers.IO) { ShareIntents.filesOf(artifact) }
        if (ShareIntents.hasReceiver(context, artifact, files)) {
            context.startActivity(ShareIntents.chooserRecording(context, artifact, files))
            viewModel.onAction(ShareAction.HandedOff)
        } else {
            viewModel.onAction(ShareAction.ExportFailed("no_apps"))
        }
    }

    var savePending by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(folder, flags) }
            viewModel.onAction(ShareAction.SetDefaultFolder(folder.toString()))
            if (savePending) saveInto(folder)
        }
        savePending = false
    }

    // Null is "Where to?"; GENERIC_PLACE is the system share's adjust step; any other value is a saved place's id.
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    val places = remember(placeState) { placeState.savedPlaces(context) }
    val saveLabel = stringResource(R.string.os_feature_sendto_impl_save)
    // Save to phone is offered once: as its saved place when there is one, otherwise as the button under the places.
    val saveIsAPlace = places.any { it.name == saveLabel }
    val chosen: SavedPlace? = target?.takeIf { it != GENERIC_PLACE }?.let { id -> places.firstOrNull { it.id == id } }
    val adjusting = target != null
    // A place that has gone (its profile was deleted) cannot be adjusted: the sheet returns to "Where to?".
    LaunchedEffect(target, chosen) {
        val current = target
        if (current != null && current != GENERIC_PLACE && chosen == null) target = null
    }
    // System Back while a place is open returns to "Where to?", as the sheet's own back arrow does; it closes the sheet only from there.
    BackHandler(enabled = target != null) { target = null }
    // Opening a place starts it on the place's own format and size; the system share keeps what the sheet already had. This runs when
    // the person opens the place, not from an effect: an effect would run again after a rotation and reset what the person had changed.
    fun openPlace(place: SavedPlace) {
        val default = defaultFor(place, placeState.placeDefaults)
        viewModel.onAction(ShareAction.SetFormat(default.format))
        viewModel.onAction(ShareAction.SetSizeTarget(default.sizeTargetBytes))
        target = place.id
    }

    // An app the file is handed to (email) takes the same file, with the message the person set; the sheet stays open behind it.
    fun handOffTo(place: SavedPlace) {
        val hand = placeState.targets.filterIsInstance<SendTarget.Hand>().firstOrNull { it.info.id == place.id }?.info ?: return
        scope.launch {
            val artifact = viewModel.buildNow() ?: return@launch
            val document = state.document ?: return@launch
            val files = withContext(Dispatchers.IO) { ShareIntents.filesOf(artifact) }
            val uris = files.map { ShareIntents.uriFor(context, File(it)) }
            // The mail app may have been uninstalled since the list was made: then the sheet says so, and the file is not reported as handed off.
            val started = runCatching {
                context.startActivity(
                    hand.intent(
                        context,
                        MessageContext(
                            document = document,
                            pageCount = state.pageCount,
                            displayName = artifact.displayName,
                            mimeType = artifact.mimeType,
                            attachments = uris,
                        ),
                    ),
                )
            }.isSuccess
            viewModel.onAction(if (started) ShareAction.HandedOff else ShareAction.ExportFailed("no_apps"))
        }
    }

    // One tap on a saved place (R.fix1): a queued place sends with the format and size it keeps; a hand-off takes the file as it keeps it.
    fun sendAtOnce(place: SavedPlace) {
        val default = defaultFor(place, placeState.placeDefaults)
        if (place.queued) {
            sendToPlace(place, default)
        } else {
            viewModel.onAction(ShareAction.SetFormat(default.format))
            viewModel.onAction(ShareAction.SetSizeTarget(default.sizeTargetBytes))
            handOffTo(place)
        }
    }

    // The recent apps' labels and icons are read from the package manager off the main thread: each one is a binder call and an icon draw,
    // which would otherwise run during composition every time the list changes.
    val recent by produceState(initialValue = emptyList<RecentApp>(), state.recentApps) {
        value = withContext(Dispatchers.IO) { recentAppsOf(context, state.recentApps) }
    }
    val headerTitle = when {
        chosen != null -> chosen.name
        adjusting -> stringResource(R.string.os_feature_sendto_impl_title)
        else -> stringResource(R.string.os_feature_sendto_impl_send_to)
    }

    // The board draws Share as a sheet risen over the document it shares: the document's title shows dimmed above it,
    // and tapping that strip closes the sheet.
    Box(modifier.fillMaxSize().background(OsTheme.colors.scrim)) {
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(96.dp)
                    .clickable(onClick = onDismiss),
            ) {
                Text(
                    text = state.document?.title.orEmpty(),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.headlineMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 28.dp),
                )
            }
            val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(
                Modifier
                    .fillMaxSize()
                    .shadow(24.dp, sheet)
                    .clip(sheet)
                    .background(OsTheme.colors.paper)
                    .border(1.dp, OsTheme.colors.rim, sheet)
                    .navigationBarsPadding()
                    .padding(start = 22.dp, end = 22.dp, bottom = 16.dp),
            ) {
                Box(
                    Modifier
                        .padding(top = 10.dp)
                        .size(width = 40.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(OsTheme.colors.outline)
                        .align(Alignment.CenterHorizontally),
                )
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (adjusting) {
                        OsBackButton(onClick = { target = null })
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = headerTitle,
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = shareFormatLine(state),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular(),
                        )
                    }
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = stringResource(R.string.os_feature_sendto_impl_cd_close),
                        onClick = onDismiss,
                    )
                }

                // The options scroll; the action below stays where a thumb is, whatever is open above it.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (target == null) {
                        WhereToStep(
                            state = state,
                            recent = recent,
                            places = places,
                            onRecent = { app ->
                                scope.launch {
                                    val artifact = viewModel.buildNow() ?: return@launch
                                    val files = withContext(Dispatchers.IO) { ShareIntents.filesOf(artifact) }
                                    // The app may have been uninstalled since it was recorded: then it says so, and is not recorded again.
                                    val started = runCatching {
                                        context.startActivity(ShareIntents.forComponent(context, artifact, files, app.component))
                                    }.isSuccess
                                    if (started) {
                                        viewModel.onAction(ShareAction.RecordRecent(app.component.packageName, app.component.className))
                                        viewModel.onAction(ShareAction.HandedOff)
                                    } else {
                                        viewModel.onAction(ShareAction.ExportFailed("no_apps"))
                                    }
                                }
                            },
                            onAllApps = { target = GENERIC_PLACE },
                            onSendPlace = { sendAtOnce(it) },
                            onChangePlace = { openPlace(it) },
                            onChange = { target = GENERIC_PLACE },
                        )
                    } else {
                        AdjustStep(
                            state = state,
                            place = chosen,
                            onAction = { viewModel.onAction(it) },
                            onMore = { moreOpen = true },
                        )
                    }

                    state.messageKey?.let { key ->
                        Text(
                            text = stringResource(shareMessageRes(key)),
                            // A saved file is good news and is not drawn as an error.
                            color = if (key == "saved") OsTheme.colors.inkMuted else OsTheme.colors.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    placeState.messageKey?.let { key ->
                        SendOutcomeText(key)
                    }
                }
                Spacer(Modifier.height(12.dp))

                if (target == null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!saveIsAPlace) OsSecondaryButton(
                            text = saveLabel,
                            icon = OsIcons.Download,
                            enabled = state.canExport && state.artifact != null,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val folder = state.defaultFolderUri?.let(Uri::parse)
                                val stillGranted = folder != null && context.contentResolver.persistedUriPermissions.any {
                                    it.uri == folder && it.isWritePermission
                                }
                                if (folder != null && stillGranted) {
                                    saveInto(folder)
                                } else {
                                    savePending = true
                                    folderPicker.launch(null)
                                }
                            },
                        )
                        // Printing a PDF goes through Android's print framework, which is what gives the user the system's print
                        // preview and every installed print service without the app knowing any of them (FR-SND-001).
                        if (state.format == ExportFormat.PDF) {
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_sendto_impl_print),
                                icon = OsIcons.Print,
                                // The print framework opens one file. A PDF cut into parts is a folder, so it is printed by saving
                                // or sharing its parts, not from here.
                                enabled = state.canExport && state.artifact?.parts == 1,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val artifact = state.artifact ?: return@OsSecondaryButton
                                    printPdf(context, artifact.path, state.document?.title.orEmpty())
                                    viewModel.onAction(ShareAction.HandedOff)
                                },
                            )
                        }
                    }
                } else {
                    val queued = chosen?.queued == true
                    OsPrimaryButton(
                        // The button names what happens: "Save to phone", not "Share to Save to phone" (critique 2026-10-26).
                        text = if (chosen != null && chosen.name == saveLabel) {
                            saveLabel
                        } else if (chosen != null) {
                            stringResource(R.string.os_feature_sendto_impl_share_to_place, chosen.name)
                        } else {
                            shareLabel(state.format)
                        },
                        icon = OsIcons.Share,
                        enabled = state.canExport,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (chosen != null && queued) {
                                // A saved place is sent through the queue. The place keeps the format and size the sheet shows
                                // now, unless they are what it already was.
                                val default = defaultFor(chosen, placeState.placeDefaults)
                                val preset = if (state.sizeTargetBytes == default.sizeTargetBytes) {
                                    default.presetId
                                } else {
                                    SharePlaces.presetFor(state.sizeTargetBytes)
                                }
                                sendToPlace(chosen, PlaceDefault(state.format, preset))
                            } else if (chosen != null) {
                                handOffTo(chosen)
                            } else {
                                scope.launch {
                                    val artifact = viewModel.buildNow() ?: return@launch
                                    val files = withContext(Dispatchers.IO) { ShareIntents.filesOf(artifact) }
                                    if (!ShareIntents.hasReceiver(context, artifact, files)) {
                                        viewModel.onAction(ShareAction.ExportFailed("no_apps"))
                                    } else {
                                        context.startActivity(ShareIntents.chooserRecording(context, artifact, files))
                                        viewModel.onAction(ShareAction.HandedOff)
                                    }
                                }
                            }
                        },
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Icon(
                        OsIcons.Shield,
                        contentDescription = null,
                        tint = OsTheme.colors.inkFaint,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_privacy_note),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    if (moreOpen) {
        OsBottomSheet(
            onDismiss = { moreOpen = false },
            title = stringResource(R.string.os_feature_sendto_impl_more_formats),
        ) {
            FormatRow(
                selected = state.format,
                isTable = state.document?.docType == DocumentType.TABLE,
                isEvidence = state.document?.docType == DocumentType.EVIDENCE,
                onSelect = { viewModel.onAction(ShareAction.SetFormat(it)) },
            )
            if (state.format == ExportFormat.PDF) {
                SizeTargetRow(
                    selected = state.sizeTargetBytes,
                    onSelect = { viewModel.onAction(ShareAction.SetSizeTarget(it)) },
                )
            }
            MoreOptions(
                state = state,
                onPageSize = { viewModel.onAction(ShareAction.SetPageSize(it)) },
                onQuality = { viewModel.onAction(ShareAction.SetQuality(it)) },
                onTemplate = { viewModel.onAction(ShareAction.SetFilenameTemplate(it)) },
                queued = chosen?.queued == true,
            )
            PresetRow(
                state = state,
                onApply = { viewModel.onAction(ShareAction.ApplyPreset(it)) },
                onSave = { viewModel.onAction(ShareAction.SavePreset(it)) },
                onDelete = { viewModel.onAction(ShareAction.DeletePreset(it)) },
            )
            OsSwitchRow(
                title = stringResource(R.string.os_feature_sendto_impl_share_safe_check_title),
                checked = state.shareSafeCheck,
                onCheckedChange = { viewModel.onAction(ShareAction.SetShareSafeCheck(it)) },
            )
            if (state.defaultFolderUri != null) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_change_folder),
                    onClick = {
                        savePending = false
                        folderPicker.launch(null)
                    },
                )
            }
            // A recipe runs on the shared file as a batch, the same as one chosen from the library's selection.
            OsTextButton(
                text = stringResource(R.string.os_feature_sendto_impl_run_recipe),
                onClick = {
                    moreOpen = false
                    onRunRecipe(documentId)
                },
            )
        }
    }
}

/** "Where to?": the recent apps, the saved places, and what the file will be. The Save and Print row sits in the sheet's footer. */
@Composable
private fun WhereToStep(
    state: ShareUiState,
    recent: List<RecentApp>,
    places: List<SavedPlace>,
    onRecent: (RecentApp) -> Unit,
    onAllApps: () -> Unit,
    onSendPlace: (SavedPlace) -> Unit,
    onChangePlace: (SavedPlace) -> Unit,
    onChange: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_recent))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            recent.forEach { app ->
                RecentTile(label = app.label, icon = app.icon, onClick = { onRecent(app) })
            }
            RecentTile(label = stringResource(R.string.os_feature_sendto_impl_all_apps), icon = null, onClick = onAllApps)
        }

        if (places.isNotEmpty()) {
            SheetLabel(stringResource(R.string.os_feature_sendto_impl_saved_places))
            SavedPlaceRows(places = places, onSend = onSendPlace, onChange = onChangePlace)
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val estimate = state.artifact?.let { Formatter.formatShortFileSize(context, it.sizeBytes) }
                ?: stringResource(R.string.os_feature_sendto_impl_size_estimating).takeIf { state.estimating }
                ?: "-"
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_goes_as, goesAsNoun(state.format), estimate),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_change), onClick = onChange)
        }
    }
}

/** The adjust step: the format and size the file is made to, the pages, the personal-numbers check and more formats. */
@Composable
private fun AdjustStep(
    state: ShareUiState,
    place: SavedPlace?,
    onAction: (ShareAction) -> Unit,
    onMore: () -> Unit,
) {
    // A saved place's file is built by the queue, which keeps the whole document and the place's own options: the pages, the
    // searchable text and the personal-numbers mask are the share's, and do not reach a place.
    val queued = place?.queued == true
    Column(Modifier.fillMaxWidth()) {
        val formats = SharePlaces.primaryFormats(state.document?.docType).let { if (state.format in it) it else it + state.format }
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_format_title))
        OsSegmentedControl(
            options = formats,
            selected = state.format,
            onSelect = { onAction(ShareAction.SetFormat(it)) },
            label = { format -> stringResource(formatLabelRes(format)) },
        )

        if (state.format == ExportFormat.PDF || state.format == ExportFormat.JPG) {
            SheetLabel(stringResource(R.string.os_feature_sendto_impl_size_title))
            val sizes: List<Long?> = SharePlaces.SIZE_PRESET_IDS.map { SharePlaces.capOf(it) }.let { presets ->
                if (state.sizeTargetBytes in presets) presets else presets + state.sizeTargetBytes
            }
            OsSegmentedControl(
                options = sizes,
                selected = state.sizeTargetBytes,
                onSelect = { onAction(ShareAction.SetSizeTarget(it)) },
                label = { bytes -> sizeLabel(bytes) },
            )
        }
        SizeEstimateCard(state)

        if (!queued && state.pageCount > 1 && !state.isPdfDocument) {
            RangeRow(
                state = state,
                onText = { onAction(ShareAction.SetRangeText(it)) },
                onClear = { onAction(ShareAction.ClearRange) },
            )
        }

        if (!queued && state.format == ExportFormat.PDF) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_searchable),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_searchable_subtitle),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    // A masked copy never carries the recognised text: the words under the black boxes would stay in it.
                    checked = state.includeTextLayer && !state.masking,
                    enabled = !state.masking,
                    onCheckedChange = { onAction(ShareAction.SetIncludeTextLayer(it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = OsTheme.colors.accent,
                        checkedBorderColor = Color.Transparent,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = OsTheme.colors.outline,
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }
        }

        // The personal-numbers check: one calm line when nothing is found, the offer and the ticked list when something is.
        if (!queued) {
            if (state.shareSafeOffered || state.maskedCopy || state.piiFindings.isNotEmpty()) {
                ShareSafeSection(
                    state = state,
                    onUseMasked = { onAction(ShareAction.UseMaskedCopy) },
                    onUseOriginal = { onAction(ShareAction.UseOriginal) },
                    onToggle = { onAction(ShareAction.ToggleFinding(it)) },
                    onCheck = { onAction(ShareAction.SetShareSafeCheck(it)) },
                )
            } else if (state.shareSafeCheck) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_share_safe_none),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else if (state.piiFindings.isNotEmpty() || state.shareSafeOffered) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_queue_note),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        Spacer(Modifier.height(8.dp))
        AdvancedRow(
            inside = listOf(
                stringResource(R.string.os_feature_sendto_impl_paper_label),
                stringResource(R.string.os_feature_sendto_impl_quality_label),
                stringResource(R.string.os_feature_sendto_impl_name_label),
            ),
            title = stringResource(R.string.os_feature_sendto_impl_more_formats),
            onClick = onMore,
        )
    }
}

/** One app under "Recent", or the system's "All apps" when [icon] is null. */
@Composable
private fun RecentTile(label: String, icon: ImageBitmap?, onClick: () -> Unit) {
    Row(
        Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = label, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
    }
}

/** An app the person has shared to, with its label and icon as the package manager has them now. */
private data class RecentApp(val component: ComponentName, val label: String, val icon: ImageBitmap?)

/** An app icon, drawn at [ICON_PX] square: the icon is a bitmap so it can sit in a Compose row. */
private fun iconOf(drawable: Drawable): ImageBitmap {
    val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, ICON_PX, ICON_PX)
    drawable.draw(Canvas(bitmap))
    return bitmap.asImageBitmap()
}

/** The recorded apps that are still installed and still open a share, in the order they were recorded. */
private fun recentAppsOf(context: Context, recorded: List<RecentShareTarget>): List<RecentApp> {
    val packages = context.packageManager
    return recorded.mapNotNull { target ->
        val component = ComponentName(target.packageName, target.className)
        runCatching {
            val info = packages.getActivityInfo(component, 0)
            RecentApp(
                component = component,
                label = info.loadLabel(packages).toString(),
                icon = runCatching { iconOf(info.loadIcon(packages)) }.getOrNull(),
            )
        }.getOrNull()
    }
}

/** The adjust step's default for [place]: what the place keeps, or for a hand-off, a PDF that fits email (kept for this share only). */
private fun defaultFor(place: SavedPlace, defaults: Map<String, PlaceDefault>): PlaceDefault =
    defaults[place.id] ?: if (place.queued) {
        PlaceDefault(ExportFormat.PDF, null)
    } else {
        PlaceDefault(ExportFormat.PDF, "email_10mb")
    }

/** The format's name as the Format segments and the chips show it. */
internal fun formatLabelRes(format: ExportFormat): Int = when (format) {
    ExportFormat.PDF -> R.string.os_feature_sendto_impl_format_pdf
    ExportFormat.JPG -> R.string.os_feature_sendto_impl_format_jpg
    ExportFormat.ZIP -> R.string.os_feature_sendto_impl_format_zip
    ExportFormat.LONG_IMAGE -> R.string.os_feature_sendto_impl_format_long_image
    ExportFormat.TXT -> R.string.os_feature_sendto_impl_format_txt
    ExportFormat.XLSX -> R.string.os_feature_sendto_impl_format_xlsx
    ExportFormat.CSV -> R.string.os_feature_sendto_impl_format_csv
    ExportFormat.EVIDENCE -> R.string.os_feature_sendto_impl_format_evidence
    ExportFormat.DOCX -> R.string.os_feature_sendto_impl_format_docx
    ExportFormat.PPTX -> R.string.os_feature_sendto_impl_format_pptx
    ExportFormat.HTML -> R.string.os_feature_sendto_impl_format_html
    ExportFormat.MARKDOWN -> R.string.os_feature_sendto_impl_format_markdown
    ExportFormat.JSON -> R.string.os_feature_sendto_impl_format_json
    ExportFormat.EPUB -> R.string.os_feature_sendto_impl_format_epub
}

/**
 * The line under the sheet's title: "PDF, 1.8 MB" (Milestone R, R.9 fix). The format is named in words and the size is shown once the
 * file is built; a file name with its extension is never on the sheet, so the share does not read as a file to manage.
 */
@Composable
private fun shareFormatLine(state: ShareUiState): String {
    val context = LocalContext.current
    val format = stringResource(formatLabelRes(state.format))
    val bytes = state.artifact?.sizeBytes ?: return format
    return stringResource(R.string.os_feature_sendto_impl_format_and_size, format, Formatter.formatShortFileSize(context, bytes))
}

/** The primary action's words for a system share: the button names the result, "Share PDF" (the glossary's one outbound verb). */
@Composable
private fun shareLabel(format: ExportFormat): String = when (format) {
    ExportFormat.PDF -> stringResource(R.string.os_feature_sendto_impl_share_pdf)
    ExportFormat.JPG -> stringResource(R.string.os_feature_sendto_impl_share_pictures)
    ExportFormat.TXT -> stringResource(R.string.os_feature_sendto_impl_share_text)
    else -> stringResource(R.string.os_feature_sendto_impl_share_format, stringResource(formatLabelRes(format)))
}

/** What the "Goes as" line calls the file: "a PDF", "pictures", "text", or the format's own name. */
@Composable
private fun goesAsNoun(format: ExportFormat): String = when (format) {
    ExportFormat.PDF -> stringResource(R.string.os_feature_sendto_impl_goes_as_pdf)
    ExportFormat.JPG -> stringResource(R.string.os_feature_sendto_impl_goes_as_pictures)
    ExportFormat.TXT -> stringResource(R.string.os_feature_sendto_impl_goes_as_text)
    else -> stringResource(R.string.os_feature_sendto_impl_goes_as_other, stringResource(formatLabelRes(format)))
}

/** A Size segment's words: Original, Fits email, Smallest, or the size a custom ceiling stands for. */
@Composable
private fun sizeLabel(bytes: Long?): String {
    val context = LocalContext.current
    return when (bytes) {
        null -> stringResource(R.string.os_feature_sendto_impl_size_original)
        SharePlaces.capOf("email_10mb") -> stringResource(R.string.os_feature_sendto_impl_size_fits_email)
        SharePlaces.capOf("smallest") -> stringResource(R.string.os_feature_sendto_impl_preset_smallest)
        else -> stringResource(R.string.os_feature_sendto_impl_size_under_bytes, Formatter.formatShortFileSize(context, bytes))
    }
}

/** The words for a share's outcome. The keys are the sheet's own (ShareAction.ExportFailed and Saved). */
internal fun shareMessageRes(key: String): Int = when (key) {
    "saved" -> R.string.os_feature_sendto_impl_saved

    "save_failed" -> R.string.os_feature_sendto_impl_save_failed

    // The share button's own precondition. Saying "the export failed" about a file that was built correctly would send the user
    // looking for free space.
    "no_apps" -> R.string.os_feature_sendto_impl_no_apps

    "share_safe_none_selected" -> R.string.os_feature_sendto_impl_share_safe_none_selected

    "pages_outside" -> R.string.os_feature_sendto_impl_pages_outside

    "export_too_many_pages" -> R.string.os_feature_sendto_impl_too_many_pages

    "export_too_large" -> R.string.os_feature_sendto_impl_too_large

    "export_no_text" -> R.string.os_feature_sendto_impl_no_text

    else -> R.string.os_feature_sendto_impl_export_failed
}
