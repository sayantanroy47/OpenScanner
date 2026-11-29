// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.sendto.RecentShareTarget
import app.openscanner.core.designsystem.component.NamedFieldDecoration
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
import app.openscanner.core.domain.export.ExportException
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.MessageContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** The sheet's target when the person chose "Change" on the system share: the adjust step with no saved place behind it. */
private const val GENERIC_PLACE = ""

/** The size, in dp, an app's icon is drawn at in "Recent". The bitmap is made at the screen's density, so it is not scaled up. */
private const val ICON_DP = 24

/**
 * The share sheet (FR-SND-001, FR-SND-002; Milestone R, R.9 "Where to first", R.fix1 "two taps").
 *
 * It opens on "Where to?": the apps this app has shared to before, the saved places, Share PDF (the system's chooser, two taps from
 * the document: A10b-102), and Save to phone and Print. Tapping a saved place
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
    /** The other documents of a multi-select share, after [documentId], in the order chosen (A10a-010). Empty for one document. */
    moreDocumentIds: List<DocumentId> = emptyList(),
    /** The one table page this share is for (A8b-012); null for the whole document. */
    pageId: String? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val shareKey = (listOf(documentId) + moreDocumentIds).joinToString(",") { it.value } + pageId.orEmpty()
    val viewModel = osAssistedViewModel<ShareViewModel>(
        key = "share-$shareKey",
        extras = documentId.asShareCreationExtras(moreDocumentIds, pageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sendTargets = osViewModel<SendTargetsViewModel>(key = "send-targets")
    val placeState by sendTargets.state.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    // A saved place's send is queued at once: the sheet closes, and the snackbar offers Undo for as long as no worker has started it.
    val sendToPlace = rememberPlaceSender(documentId) { place, queued ->
        undoHost?.offerUndo(
            message = resources.getString(
                if (queued.waits) R.string.os_feature_sendto_impl_waits_in_sending_for else R.string.os_feature_sendto_impl_queued_for,
                place.name,
            ),
            undoLabel = resources.getString(R.string.os_feature_sendto_impl_undo),
            onUndo = {
                if (!sendTargets.undoQueued(queued.jobId)) {
                    undoHost?.show(resources.getString(R.string.os_feature_sendto_impl_undo_started))
                }
            },
        )
        onDismiss()
    }

    val scope = rememberCoroutineScope()
    // The masked copy's name ends with the reader's word for "masked", which the view model has no context to read itself.
    val maskedSuffix = stringResource(R.string.os_feature_sendto_impl_masked_suffix)
    LaunchedEffect(maskedSuffix) { viewModel.onAction(ShareAction.SetMaskedSuffix(maskedSuffix)) }
    // A combined file's name ends with "and N more" for the other documents, in the reader's words.
    val moreWords = stringResource(R.string.os_feature_sendto_impl_more_words)
    LaunchedEffect(moreWords) { viewModel.onAction(ShareAction.SetMoreWords(moreWords)) }
    // A send's outcome ("Queued for X", "Already sent") is for the sheet it was asked from. It is cleared when that sheet closes, so the
    // next sheet does not show it again.
    DisposableEffect(Unit) { onDispose { sendTargets.dismissMessage() } }
    // Saving writes into a folder the person chose once: the picker returns a tree, the app keeps a persisted grant on it,
    // and every later save is one tap with no storage permission (FR-SND-002, M1 1.11-10).
    fun saveInto(folder: Uri) {
        if (state.artifact == null || viewModel.uiState.value.busy) return
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            // Through buildNow, so a share protected with a password saves the protected copy, never the open one (A10b-103).
            val artifact = viewModel.buildNow()
            if (artifact == null) {
                viewModel.onAction(ShareAction.ClearBusy)
                return@launch
            }
            val saved = withContext(Dispatchers.IO) {
                FolderSaver.save(artifact, SafFolderSink(context.contentResolver, folder))
            }
            viewModel.onAction(if (saved != null) ShareAction.Saved(saved) else ShareAction.ExportFailed("save_failed"))
        }
    }

    var quickDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(quick, state.artifact, state.estimating, state.piiChecked) {
        val artifact = state.artifact
        if (!quick || quickDone || artifact == null || state.estimating) return@LaunchedEffect
        // The chooser opens only after the personal-numbers check has read the pages (A10a-001). A check that found something is
        // answered on this sheet first: the offer is shown, and the person shares from here.
        if (!state.piiChecked) return@LaunchedEffect
        quickDone = true
        // A share that asked for a password is not handed over from here: this artifact is the open copy (the person shares from the sheet).
        if (state.shareSafeOffered || state.protectAsked) return@LaunchedEffect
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

    // The folder the person chose, when it can still be written to: its write grant is held. Null when none is chosen or the grant has gone.
    fun usableFolder(): Uri? {
        val folder = state.defaultFolderUri?.let(Uri::parse) ?: return null
        return folder.takeIf { uri -> context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission } }
    }

    // The file the Save-as screen is writing. It is kept across a rotation, so the screen's answer still finds the file.
    var pendingSave by rememberSaveable(stateSaver = PendingSaveSaver) { mutableStateOf<PendingSave?>(null) }
    // The system's "Save as" screen for one file: the person names it and picks the place, which can be a folder inside Download (F2).
    val createSaveFile = rememberLauncherForActivityResult(CreateSaveFile()) { destination ->
        val pending = pendingSave
        pendingSave = null
        if (destination == null || pending == null) {
            // Backed out: nothing is saved and nothing is said.
            viewModel.onAction(ShareAction.ClearBusy)
        } else {
            scope.launch {
                val written = withContext(Dispatchers.IO) {
                    SaveAsWriter.write(context.contentResolver, destination) { File(pending.path).inputStream() }
                }
                if (written) {
                    // The snackbar says where the file went, and the sheet closes with it showing (F2).
                    viewModel.onAction(ShareAction.Saved(1))
                    undoHost?.show(saveConfirmation(context, destination, pending.name))
                    onDismiss()
                } else {
                    viewModel.onAction(ShareAction.ExportFailed("save_failed"))
                }
            }
        }
    }

    // Save to phone with no usable folder. One file goes to the "Save as" screen; several (a picture per page) go to the folder picker,
    // which writes them all. [default] is a saved place's format and size; null keeps what the sheet shows.
    fun saveWithoutFolder(default: PlaceDefault?) {
        if (viewModel.uiState.value.busy) return
        if (default != null) {
            viewModel.onAction(ShareAction.SetFormat(default.format))
            viewModel.onAction(ShareAction.SetSizeTarget(default.sizeTargetBytes))
        }
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            // Through buildNow, so a share protected with a password is the protected copy, never the open one (A10b-103).
            val artifact = viewModel.buildNow()
            if (artifact == null) {
                viewModel.onAction(ShareAction.ClearBusy)
                return@launch
            }
            // No folder is usable on this path (the callers save into one when there is one), so the route is Save as or the picker.
            if (SaveRoutes.choose(folderUsable = false, singleFile = artifact.isSingleFile()) == SaveRoute.ASK_WHERE) {
                val mimeType = artifact.mimeType.ifBlank { DEFAULT_SAVE_MIME }
                pendingSave = PendingSave(artifact.path, artifact.displayName, mimeType)
                createSaveFile.launch(SaveFileRequest(mimeType, artifact.displayName))
            } else {
                viewModel.onAction(ShareAction.ClearBusy)
                savePending = true
                folderPicker.launch(FolderPickerStart.uri)
            }
        }
    }

    // A saved place is sent through the queue, which writes into the chosen folder. Save to phone with no usable folder cannot be (the send
    // would fail), so the file is saved here instead, through saveWithoutFolder.
    fun sendToSavedPlace(place: SavedPlace, default: PlaceDefault) {
        if (place.id == DestinationIds.FOLDER && usableFolder() == null) {
            saveWithoutFolder(default)
        } else {
            sendToPlace(place, default)
        }
    }

    // Null is "Where to?"; GENERIC_PLACE is the system share's adjust step; any other value is a saved place's id.
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    // A place that sends from the background queue takes one document, so a share of several documents does not offer those places.
    val places = remember(placeState, moreDocumentIds) {
        placeState.savedPlaces(context).filter { moreDocumentIds.isEmpty() || !it.queued }
    }
    val saveLabel = stringResource(R.string.os_feature_sendto_impl_save)
    // Save to phone is offered once: as its saved place when there is one, otherwise as the button under the places.
    val saveIsAPlace = places.any { it.name == saveLabel }
    val chosen: SavedPlace? = target?.takeIf { it != GENERIC_PLACE }?.let { id -> places.firstOrNull { it.id == id } }
    val adjusting = target != null
    // Save to phone writes on this phone, so the sheet can save the copy it built itself. With a masked copy or this share's password
    // on it does: the queue would send the pages as they are, which left "Share a masked copy" then "Save to phone" a dead end (DT6-A6).
    val savesHere = chosen?.id == DestinationIds.FOLDER
    val savingHere = savesHere && (state.maskedCopy || state.protectAsked)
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
        if (viewModel.uiState.value.busy) return
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            val artifact = viewModel.buildNow()
            val document = state.document
            if (artifact == null || document == null) {
                viewModel.onAction(ShareAction.ClearBusy)
                return@launch
            }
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

    // The system's chooser with the file as the sheet now makes it. Busy from the tap until the chooser is open or the share has failed,
    // so a second tap cannot open a second chooser.
    fun shareWithSystem() {
        if (viewModel.uiState.value.busy) return
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            val artifact = viewModel.buildNow()
            if (artifact == null) {
                viewModel.onAction(ShareAction.ClearBusy)
                return@launch
            }
            val files = withContext(Dispatchers.IO) { ShareIntents.filesOf(artifact) }
            if (!ShareIntents.hasReceiver(context, artifact, files)) {
                viewModel.onAction(ShareAction.ExportFailed("no_apps"))
            } else {
                val started = runCatching {
                    context.startActivity(ShareIntents.chooserRecording(context, artifact, files))
                }.isSuccess
                viewModel.onAction(if (started) ShareAction.HandedOff else ShareAction.ExportFailed("no_apps"))
            }
        }
    }

    // One tap on a saved place (R.fix1): a queued place sends with the format and size it keeps; a hand-off takes the file as it keeps it.
    fun sendAtOnce(place: SavedPlace) {
        val default = defaultFor(place, placeState.placeDefaults)
        if (place.queued) {
            // The queue sends a place's pages as they are, so a tap sends only once the personal-numbers answer is in (or there is nothing
            // to answer). Otherwise the place opens, and its adjust step carries the choice, so nothing goes out unasked.
            if (state.placeCanSend) sendToSavedPlace(place, default) else openPlace(place)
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
                    // The file name and the message are typed here: the sheet's content rises above the keyboard (N1).
                    .imePadding()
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
                        // The offer comes first on this step: the share buttons below wait for its answer, so its two choices are here too.
                        if (state.shareSafeOffered) {
                            ShareSafeOffer(
                                findings = state.piiFindings,
                                title = stringResource(R.string.os_feature_sendto_impl_share_safe_title),
                                onUseMasked = { viewModel.onAction(ShareAction.UseMaskedCopy) },
                                onUseOriginal = { viewModel.onAction(ShareAction.UseOriginal) },
                            )
                        }
                        WhereToStep(
                            state = state,
                            recent = recent,
                            places = places,
                            onRecent = { app ->
                                if (!viewModel.uiState.value.busy) {
                                    viewModel.onAction(ShareAction.MarkBusy)
                                    scope.launch {
                                        val artifact = viewModel.buildNow()
                                        if (artifact == null) {
                                            viewModel.onAction(ShareAction.ClearBusy)
                                            return@launch
                                        }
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
                            savingHere = savingHere,
                            onAction = { viewModel.onAction(it) },
                            onMore = { moreOpen = true },
                        )
                    }

                    state.messageKey?.let { key ->
                        if (key == ExportException.REASON_PAGES_NOT_DRAWN && state.messagePages.isNotEmpty()) {
                            PagesNotDrawnNotice(
                                pages = state.messagePages,
                                onRetry = { viewModel.onAction(ShareAction.RetryExport) },
                                onLeaveOut = { viewModel.onAction(ShareAction.ExportWithoutPages(state.messagePages)) },
                            )
                        } else {
                            Text(
                                text = stringResource(shareMessageRes(key)),
                                // A saved file is good news and is not drawn as an error.
                                color = if (key == "saved") OsTheme.colors.inkMuted else OsTheme.colors.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                // A send's outcome stands beside the button that asked for it. At the end of the step's own scrolling part it was
                // below the fold, and "Already sent" or "Choose a folder first" was a button that did nothing (DT7-C7a).
                placeState.messageKey?.let { key ->
                    Box(Modifier.padding(bottom = 8.dp)) { SendOutcomeText(key) }
                }
                // What holds the buttons below, said beside them: the answer to the offer, or the password problem on this step.
                if (state.shareSafeOffered) {
                    val chooseWords = if (chosen?.queued == true && !savesHere) {
                        R.string.os_feature_sendto_impl_choose_original_first
                    } else {
                        R.string.os_feature_sendto_impl_choose_first
                    }
                    Text(
                        text = stringResource(chooseWords),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                } else if (target == null && state.protectAsked) {
                    state.passwordProblem?.let { problem ->
                        Text(
                            text = stringResource(passwordProblemRes(problem)),
                            color = OsTheme.colors.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }

                if (target == null) {
                    // A10b-102: the system share is on the first step, so a fresh scan is two taps from the chooser (Share, Share PDF),
                    // with the format and size the line above names. "Change" is still there for anything else.
                    OsPrimaryButton(
                        text = shareLabel(state.format),
                        icon = OsIcons.Share,
                        enabled = state.canExport && state.artifact != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { shareWithSystem() },
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!saveIsAPlace)
                            OsSecondaryButton(
                                text = saveLabel,
                                icon = OsIcons.Download,
                                enabled = state.canExport && state.artifact != null,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val folder = usableFolder()
                                    if (folder != null) saveInto(folder) else saveWithoutFolder(default = null)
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
                                    if (viewModel.uiState.value.busy) return@OsSecondaryButton
                                    viewModel.onAction(ShareAction.MarkBusy)
                                    // Through buildNow, so a share protected with a password prints the protected copy, never the open one (A10b-103).
                                    scope.launch {
                                        val artifact = viewModel.buildNow()
                                        if (artifact == null) {
                                            viewModel.onAction(ShareAction.ClearBusy)
                                            return@launch
                                        }
                                        // Counted as handed off only when the print service took the file; a device with none says so.
                                        if (printPdf(context, artifact.path, state.document?.title.orEmpty())) {
                                            viewModel.onAction(ShareAction.HandedOff)
                                        } else {
                                            viewModel.onAction(ShareAction.ExportFailed("no_apps"))
                                        }
                                    }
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
                        // A saved place waits for the answer, and for a masked copy or a password to be dropped: it cannot carry them.
                        // Save to phone can: the sheet saves the masked or protected file it built.
                        enabled = when {
                            savingHere -> state.canExport && state.artifact != null
                            queued -> state.placeCanSend
                            else -> state.canExport
                        },
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (savingHere) {
                                val folder = usableFolder()
                                if (folder != null) saveInto(folder) else saveWithoutFolder(default = null)
                            } else if (chosen != null && queued) {
                                // A saved place is sent through the queue. The place keeps the format and size the sheet shows
                                // now, unless they are what it already was.
                                val default = defaultFor(chosen, placeState.placeDefaults)
                                val preset = if (state.sizeTargetBytes == default.sizeTargetBytes) {
                                    default.presetId
                                } else {
                                    SharePlaces.presetFor(state.sizeTargetBytes)
                                }
                                sendToSavedPlace(chosen, PlaceDefault(state.format, preset))
                            } else if (chosen != null) {
                                handOffTo(chosen)
                            } else {
                                shareWithSystem()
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
                queued = chosen?.queued == true && !savingHere,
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
                        folderPicker.launch(FolderPickerStart.uri)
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
        // The line on what the file will be, with its "Change" first: it is the one way to the adjust step for the system share, so it is not
        // left below the places, where a short sheet scrolls it out of sight.
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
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
        // Once the masked copy is chosen the offer closes, and nothing else on the sheet said which copy goes (DT7-C1).
        if (state.masking) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_goes_masked),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodySmall,
            )
        }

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
    }
}

/** The adjust step: the format and size the file is made to, the pages, the personal-numbers check and more formats. */
@Composable
private fun AdjustStep(
    state: ShareUiState,
    place: SavedPlace?,
    /** True when Save to phone saves the file this sheet built (a masked or protected copy), so the share's own options apply to it. */
    savingHere: Boolean,
    onAction: (ShareAction) -> Unit,
    onMore: () -> Unit,
) {
    // A saved place's file is built by the queue, which keeps the whole document and the place's own options: the pages, the
    // searchable text and the personal-numbers mask are the share's, and do not reach a place.
    val queued = place?.queued == true && !savingHere
    // Save to phone can take a masked or protected copy, so it shows both choices even while the queue would still send it.
    val savesHere = place?.id == DestinationIds.FOLDER
    Column(Modifier.fillMaxWidth()) {
        val formats = SharePlaces.primaryFormats(state.document?.docType).let { if (state.format in it) it else it + state.format }
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_format_title))
        OsSegmentedControl(
            options = formats,
            selected = state.format,
            onSelect = { onAction(ShareAction.SetFormat(it)) },
            label = { format -> stringResource(formatLabelRes(format)) },
        )

        if (!queued && state.multi && state.format == ExportFormat.PDF) {
            SheetLabel(stringResource(R.string.os_feature_sendto_impl_combine_title))
            OsSegmentedControl(
                options = listOf(true, false),
                selected = state.combine,
                onSelect = { onAction(ShareAction.SetCombine(it)) },
                label = { one ->
                    stringResource(
                        if (one) R.string.os_feature_sendto_impl_combine_one else R.string.os_feature_sendto_impl_combine_separate,
                    )
                },
            )
        }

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

        if (!queued && state.pageCount > 1 && !state.isPdfDocument && !state.multi) {
            RangeRow(
                state = state,
                onText = { onAction(ShareAction.SetRangeText(it)) },
                onClear = { onAction(ShareAction.ClearRange) },
            )
        }

        if (!queued && state.format == ExportFormat.PDF) {
            // The whole row is the switch: its words are its label, so TalkBack reads "Searchable text, switch" and not a bare switch.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .toggleable(
                        value = state.includeTextLayer && !state.masking,
                        // A PDF keeps its own text layer, so the switch does nothing for it; the paper note above says so.
                        enabled = !state.masking && !state.isPdfDocument,
                        role = Role.Switch,
                        onValueChange = { onAction(ShareAction.SetIncludeTextLayer(it)) },
                    ),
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
                    enabled = !state.masking && !state.isPdfDocument,
                    // The row above takes the tap and is the one control TalkBack reads, so the switch itself reports no change.
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = OsTheme.colors.onAccentFill,
                        checkedTrackColor = OsTheme.colors.accentFill,
                        checkedBorderColor = Color.Transparent,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = OsTheme.colors.outline,
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }
        }

        // A10b-103: a password for this one share, PDF only, never saved. A saved place has its own password in its profile.
        if ((!queued || savesHere) && state.format == ExportFormat.PDF) {
            OneOffPasswordSection(state = state, onAction = onAction)
        }

        // The personal-numbers check: one calm line when nothing is found, the offer and the ticked list when something is.
        if (!queued || savesHere) {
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
        } else {
            // A saved place cannot carry a masked copy or this share's password, so its offer is only "Share as it is", and the note says
            // where the numbers can be hidden instead. The offer is shown while it waits for the answer, and while a masked copy is on.
            if (state.piiFindings.isNotEmpty() && (state.shareSafeOffered || state.maskedCopy)) {
                ShareSafeOffer(
                    findings = state.piiFindings,
                    title = stringResource(R.string.os_feature_sendto_impl_share_safe_queue_title),
                    onUseMasked = null,
                    onUseOriginal = { onAction(ShareAction.UseOriginal) },
                )
            }
            if (state.piiFindings.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_share_safe_queue_note),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (state.protectAsked) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_protect_not_for_place),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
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

/**
 * "Protect with a password" for this share (A10b-103): off by default; on, a password, the same again, and a hint on how hard it is
 * to guess. The share waits until the two match. Nothing here is saved: the password lives in the sheet's state until it closes.
 */
@Composable
private fun OneOffPasswordSection(state: ShareUiState, onAction: (ShareAction) -> Unit) {
    OsSwitchRow(
        title = stringResource(R.string.os_feature_sendto_impl_protect_title),
        subtitle = stringResource(R.string.os_feature_sendto_impl_protect_subtitle),
        checked = state.protectOn,
        onCheckedChange = { onAction(ShareAction.SetProtect(it)) },
    )
    if (!state.protectOn) return
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val passwordLabel = stringResource(R.string.os_feature_sendto_impl_protect_password)
        val confirmLabel = stringResource(R.string.os_feature_sendto_impl_protect_confirm)
        SheetLabel(passwordLabel, Modifier.clearAndSetSemantics { })
        SharePasswordField(
            value = state.oneOffPassword,
            onValueChange = { onAction(ShareAction.SetOneOffPassword(it)) },
            label = passwordLabel,
        )
        if (state.oneOffPassword.isNotEmpty()) {
            Text(
                text = stringResource(strengthRes(PasswordStrength.of(state.oneOffPassword))),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        SheetLabel(confirmLabel, Modifier.clearAndSetSemantics { })
        SharePasswordField(
            value = state.oneOffConfirm,
            onValueChange = { onAction(ShareAction.SetOneOffConfirm(it)) },
            label = confirmLabel,
        )
        // A problem is said once there is something to say it about: an empty pair is the start, not a mistake.
        val problem = state.passwordProblem?.takeIf { state.oneOffPassword.isNotEmpty() && state.oneOffConfirm.isNotEmpty() }
            ?: state.passwordProblem?.takeIf { it == PdfPasswords.REASON_TOO_LONG }
        if (problem != null) {
            Text(
                text = stringResource(passwordProblemRes(problem)),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_protect_note),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A masked password field with the password keyboard; its label is the line above it, which also names it for TalkBack. */
@Composable
private fun SharePasswordField(value: String, onValueChange: (String) -> Unit, label: String) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = OsTheme.colors.ink),
        cursorBrush = SolidColor(OsTheme.colors.accent),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        decorationBox = { innerTextField -> NamedFieldDecoration(label, innerTextField) },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .background(OsTheme.colors.field)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

private fun strengthRes(strength: PasswordStrength): Int = when (strength) {
    PasswordStrength.WEAK -> R.string.os_feature_sendto_impl_protect_weak
    PasswordStrength.FAIR -> R.string.os_feature_sendto_impl_protect_fair
    PasswordStrength.STRONG -> R.string.os_feature_sendto_impl_protect_strong
}

private fun passwordProblemRes(key: String): Int = when (key) {
    PdfPasswords.REASON_TOO_LONG -> R.string.os_feature_sendto_impl_protect_too_long
    PdfPasswords.REASON_MISMATCH -> R.string.os_feature_sendto_impl_protect_mismatch
    else -> R.string.os_feature_sendto_impl_protect_empty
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

/** An app icon, drawn [px] square: the icon is a bitmap so it can sit in a Compose row. */
private fun iconOf(drawable: Drawable, px: Int): ImageBitmap {
    val bitmap = createBitmap(px, px, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, px, px)
    drawable.draw(Canvas(bitmap))
    return bitmap.asImageBitmap()
}

/** The recorded apps that are still installed and still open a share, in the order they were recorded. */
private fun recentAppsOf(context: Context, recorded: List<RecentShareTarget>): List<RecentApp> {
    val packages = context.packageManager
    val px = (ICON_DP * context.resources.displayMetrics.density).roundToInt()
    return recorded.mapNotNull { target ->
        val component = ComponentName(target.packageName, target.className)
        runCatching {
            val info = packages.getActivityInfo(component, 0)
            RecentApp(
                component = component,
                label = info.loadLabel(packages).toString(),
                icon = runCatching { iconOf(info.loadIcon(packages), px) }.getOrNull(),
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
    ExportFormat.PNG -> R.string.os_feature_sendto_impl_format_png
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

/**
 * A page that could not be drawn stops the copy, and the sheet names it (A4c-010). Retry builds the same copy again; "Export without
 * page N" builds it with those pages left out, so the person decides what is missing from the file.
 */
@Composable
private fun PagesNotDrawnNotice(pages: List<Int>, onRetry: () -> Unit, onLeaveOut: () -> Unit) {
    val numbers = pages.joinToString(", ")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = pluralStringResource(R.plurals.os_feature_sendto_impl_pages_not_drawn, pages.size, numbers),
            color = OsTheme.colors.error,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_retry_export), onClick = onRetry)
            OsTextButton(
                text = pluralStringResource(R.plurals.os_feature_sendto_impl_export_without_pages, pages.size, numbers),
                onClick = onLeaveOut,
            )
        }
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

    // A send that waits for the personal-numbers answer, or for the check to finish, says so rather than doing nothing (buildNow).
    ShareViewModel.MESSAGE_CHOOSE_FIRST -> R.string.os_feature_sendto_impl_choose_first

    ShareViewModel.MESSAGE_CHECKING -> R.string.os_feature_sendto_impl_share_safe_checking

    // The one-off password's problem, as the password field names it (buildNow refuses the send with the same key).
    PdfPasswords.REASON_EMPTY -> R.string.os_feature_sendto_impl_protect_empty

    PdfPasswords.REASON_TOO_LONG -> R.string.os_feature_sendto_impl_protect_too_long

    PdfPasswords.REASON_MISMATCH -> R.string.os_feature_sendto_impl_protect_mismatch

    "pages_outside" -> R.string.os_feature_sendto_impl_pages_outside

    "preset_save_failed" -> R.string.os_feature_sendto_impl_preset_save_failed

    "export_too_many_pages" -> R.string.os_feature_sendto_impl_too_many_pages

    "export_pdf_protected" -> R.string.os_feature_sendto_impl_pdf_protected_range

    "export_pdf_range_unavailable" -> R.string.os_feature_sendto_impl_pdf_range_unavailable

    // A masked copy asked for in a text or office format: the sheet only builds masks for the picture formats (A4a-015).
    "export_masked_format" -> R.string.os_feature_sendto_impl_masked_format

    "export_too_large" -> R.string.os_feature_sendto_impl_too_large

    "export_no_text" -> R.string.os_feature_sendto_impl_no_text

    ShareViewModel.MESSAGE_PROTECT_FAILED -> R.string.os_feature_sendto_impl_protect_failed

    else -> R.string.os_feature_sendto_impl_export_failed
}
