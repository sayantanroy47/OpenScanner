// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.signature.SignatureSettings
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.applock.api.AppLockConfirmation
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.signature.InkStroke
import app.openscanner.engine.signature.PageLine
import app.openscanner.engine.signature.PlacementGeometry
import app.openscanner.engine.signature.SignatureBitmap
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.engine.signature.SignaturePlacement
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** What the signature layer shows right now, over one document. */
data class SignatureOverlayState(
    /** The pending placements, with any move or turn in progress applied. */
    val placements: List<SignaturePlacement> = emptyList(),
    val library: List<SignatureAssetRecord> = emptyList(),
    /** The library's pictures, decoded for the screen, by asset id. */
    val pictures: Map<String, Bitmap> = emptyMap(),
    val sheet: SignatureSheet = SignatureSheet.NONE,
    val selectedId: String? = null,
    val confirming: Boolean = false,
    val writing: Boolean = false,
    val notice: SignatureNotice? = null,
    /** The setting: a confirmation before a signature is placed (FR-SIG-002). Only has effect while [confirmAvailable]. */
    val confirmBeforeUse: Boolean = false,
    /** True when the app lock is set and a strong biometric is usable, so the setting can be offered and honoured. */
    val confirmAvailable: Boolean = false,
    /** The date-stamp format the person last chose (FR-SIG-003). */
    val dateFormat: DateStampFormat = DateStampFormat.DEFAULT,
) {
    /** True when placing a signature must first be confirmed with the app lock. */
    val requiresConfirmation: Boolean get() = confirmBeforeUse && confirmAvailable
}

/** What the person did on the signature layer. Geometry is in points and carries the page's size, so a move stays on the page. */
sealed interface SignatureOverlayAction {
    data class OpenSheet(val sheet: SignatureSheet) : SignatureOverlayAction

    data object CloseSheet : SignatureOverlayAction

    /** Puts a library signature on [page], at the default place, snapped to a rule when one is under it. */
    data class Place(val assetId: String, val page: Int, val pageWidthPt: Float, val pageHeightPt: Float) : SignatureOverlayAction

    data class Select(val id: String?) : SignatureOverlayAction

    /** A drag in progress: the placement follows the finger and is saved when the gesture ends. */
    data class Move(val id: String, val dxPt: Float, val dyPt: Float, val pageWidthPt: Float, val pageHeightPt: Float) :
        SignatureOverlayAction

    /** A corner drag in progress, as a factor on the size since the last report. */
    data class Resize(val id: String, val factor: Float, val pageWidthPt: Float, val pageHeightPt: Float) : SignatureOverlayAction

    /** A rotation in progress, in degrees since the last report. */
    data class Turn(val id: String, val degrees: Float) : SignatureOverlayAction

    /** The gesture ended: the placement is saved, and a move snaps onto a rule under it. */
    data class EndGesture(val id: String, val snap: Boolean, val pageWidthPt: Float, val pageHeightPt: Float) : SignatureOverlayAction

    data class Remove(val id: String) : SignatureOverlayAction

    data object AskFinalize : SignatureOverlayAction

    data object CancelFinalize : SignatureOverlayAction

    data object Finalize : SignatureOverlayAction

    data class CreateFromStrokes(val kind: SignatureKind, val strokes: List<InkStroke>) : SignatureOverlayAction

    /** A typed signature, already rendered on the screen (it has the typeface). */
    data class CreateFromRendered(val kind: SignatureKind, val signature: SignatureBitmap) : SignatureOverlayAction

    data class CreateFromPicture(val kind: SignatureKind, val file: File) : SignatureOverlayAction

    data class RemoveFromLibrary(val assetId: String) : SignatureOverlayAction

    data object DismissNotice : SignatureOverlayAction

    /** Gives a library entry a new label (FR-SIG-002). */
    data class Rename(val assetId: String, val label: String) : SignatureOverlayAction

    /** Sets the ink colour of a placement, or back to the colour it was made in when [rgb] is null (FR-SIG-003). */
    data class SetColour(val id: String, val rgb: Int?) : SignatureOverlayAction

    /** Puts a date stamp on [page], in [format] and today's date (FR-SIG-003). */
    data class PlaceDate(val page: Int, val pageWidthPt: Float, val pageHeightPt: Float, val format: DateStampFormat) :
        SignatureOverlayAction

    /** Turns the confirmation before a signature is used on or off (FR-SIG-002). Has no effect while the app lock is not set. */
    data class SetConfirmBeforeUse(val on: Boolean) : SignatureOverlayAction

    /** Sets the date-stamp format the person chose (FR-SIG-003). */
    data class SetDateFormat(val format: DateStampFormat) : SignatureOverlayAction
}

/**
 * The signature layer's ViewModel, one per document (M3 3.4, FR-SIG-002 to FR-SIG-004).
 *
 * What is stored is the database's: the pending placements and the library. A gesture in progress is kept beside it, so a drag is
 * drawn at the finger's place without a write for every movement, and it is saved once when the finger lifts. Snapping and the
 * ruled lines it uses come from the page, which is read once and kept.
 */
@AssistedInject
class SignatureOverlayViewModel(
    @Assisted private val documentId: DocumentId,
    private val signatures: SignatureRepository,
    private val saver: SignatureSaver,
    private val finalizer: SignatureFinalizer,
    private val files: DocumentFiles,
    private val engine: PdfEngine,
    private val dispatchers: AppDispatchers,
    private val settings: TypedSettingsStore<SignatureSettings>,
    private val appLockConfirmation: AppLockConfirmation,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(SignatureOverlayViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): SignatureOverlayViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("SignatureOverlayViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): SignatureOverlayViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** The height of a date stamp, in points: about the size of body text on the page. */
        const val DATE_STAMP_HEIGHT_PT: Float = 18f

        /** The width of one character of a date stamp, in ems, so the box is about the text's length. */
        const val DATE_STAMP_CHAR_EM: Float = 0.56f
    }

    private val mutable = MutableStateFlow(SignatureOverlayState())
    val state: StateFlow<SignatureOverlayState> = mutable.asStateFlow()

    /** The placements as the database holds them. */
    private var stored: List<SignaturePlacement> = emptyList()

    /** The placements being moved, turned or resized right now. They replace the stored ones until the gesture is saved. */
    private val live = HashMap<String, SignaturePlacement>()

    private val pictures = HashMap<String, Bitmap>()
    private val readerLock = Mutex()
    private var reader: PageRuleReader? = null

    init {
        viewModelScope.launch {
            signatures.observePlacements(documentId).collect { rows ->
                stored = rows.map(SignatureOverlayModel::placementOf)
                publishPlacements()
            }
        }
        viewModelScope.launch {
            signatures.observeLibrary().collect { rows ->
                mutable.update { it.copy(library = rows) }
                loadPictures(rows)
            }
        }
        viewModelScope.launch {
            settings.flow.collect { stored ->
                mutable.update {
                    it.copy(confirmBeforeUse = stored.confirmBeforeUse, dateFormat = DateStampFormat.fromName(stored.dateFormat))
                }
            }
        }
        refreshConfirmAvailability()
    }

    /** Asks the app lock whether a confirmation can be shown now: the lock may have been set up or removed since the layer opened. */
    private fun refreshConfirmAvailability() {
        viewModelScope.launch {
            val available = appLockConfirmation.isAvailable()
            mutable.update { it.copy(confirmAvailable = available) }
        }
    }

    /**
     * Places [action] (a [SignatureOverlayAction.Place] or [SignatureOverlayAction.PlaceDate]) after the person has confirmed it with the
     * app lock, when the setting asks for that (FR-SIG-002). The strings are the screen's; the decision is this ViewModel's.
     */
    suspend fun placeAfterConfirmation(
        context: Context,
        action: SignatureOverlayAction,
        confirmTitle: String,
        confirmSubtitle: String,
        confirmCancel: String,
    ) {
        if (mutable.value.requiresConfirmation) {
            val confirmed = appLockConfirmation.confirm(context, confirmTitle, confirmSubtitle, confirmCancel)
            if (!confirmed) return
        }
        onAction(action)
    }

    fun onAction(action: SignatureOverlayAction) {
        when (action) {
            is SignatureOverlayAction.OpenSheet -> {
                mutable.update { it.copy(sheet = action.sheet, notice = null) }
                if (action.sheet == SignatureSheet.LIBRARY) refreshConfirmAvailability()
            }
            SignatureOverlayAction.CloseSheet -> mutable.update { it.copy(sheet = SignatureSheet.NONE) }
            is SignatureOverlayAction.Place -> viewModelScope.launch { place(action) }
            is SignatureOverlayAction.Select -> mutable.update { it.copy(selectedId = action.id) }
            is SignatureOverlayAction.Move -> move(action)
            is SignatureOverlayAction.Resize -> resize(action)
            is SignatureOverlayAction.Turn -> turn(action)
            is SignatureOverlayAction.EndGesture -> viewModelScope.launch { endGesture(action) }
            is SignatureOverlayAction.Remove -> viewModelScope.launch { remove(action.id) }
            SignatureOverlayAction.AskFinalize -> mutable.update { it.copy(confirming = true) }
            SignatureOverlayAction.CancelFinalize -> mutable.update { it.copy(confirming = false) }
            SignatureOverlayAction.Finalize -> viewModelScope.launch { finalize() }
            is SignatureOverlayAction.CreateFromStrokes -> viewModelScope.launch {
                keep(action.kind, MakerInput.Drawn(action.strokes))
            }
            is SignatureOverlayAction.CreateFromRendered -> viewModelScope.launch {
                keep(action.kind, MakerInput.Typed(action.signature))
            }
            is SignatureOverlayAction.CreateFromPicture -> viewModelScope.launch {
                keep(action.kind, MakerInput.Picture(action.file))
            }
            is SignatureOverlayAction.RemoveFromLibrary -> viewModelScope.launch { removeFromLibrary(action.assetId) }
            SignatureOverlayAction.DismissNotice -> mutable.update { it.copy(notice = null) }
            is SignatureOverlayAction.Rename -> viewModelScope.launch {
                signatures.renameAsset(action.assetId, action.label)
            }
            is SignatureOverlayAction.SetColour -> viewModelScope.launch { setColour(action.id, action.rgb) }
            is SignatureOverlayAction.PlaceDate -> viewModelScope.launch { placeDate(action) }
            is SignatureOverlayAction.SetConfirmBeforeUse -> viewModelScope.launch {
                settings.update { it.copy(confirmBeforeUse = action.on) }
            }
            is SignatureOverlayAction.SetDateFormat -> viewModelScope.launch {
                settings.update { it.copy(dateFormat = action.format.name) }
            }
        }
    }

    private suspend fun setColour(id: String, rgb: Int?) {
        val base = currentOf(id) ?: return
        val recoloured = base.copy(colourRgb = rgb)
        signatures.savePlacement(SignatureOverlayModel.recordOf(recoloured, documentId))
        stored = stored.map { if (it.id == id) recoloured else it }
        live.remove(id)
        publishPlacements()
    }

    /** Places today's date, as text, in the chosen format. The stamp is a text placement, written as text at Finalize. */
    private suspend fun placeDate(action: SignatureOverlayAction.PlaceDate) {
        val text = action.format.format(System.currentTimeMillis())
        val placed = PlacementGeometry.newStampPlacement(
            id = signatures.newPlacementId(),
            pageIndex = action.page,
            text = text,
            widthPt = text.length * DATE_STAMP_HEIGHT_PT * DATE_STAMP_CHAR_EM,
            heightPt = DATE_STAMP_HEIGHT_PT,
            pageWidthPt = action.pageWidthPt,
            pageHeightPt = action.pageHeightPt,
            colourRgb = null,
        )
        val rules = rulesOf(action.page, action.pageWidthPt, action.pageHeightPt)
        val final = PlacementGeometry.snapped(placed, rules, action.pageWidthPt, action.pageHeightPt).placement
        signatures.savePlacement(SignatureOverlayModel.recordOf(final, documentId))
        stored = stored + final
        mutable.update { it.copy(sheet = SignatureSheet.NONE, selectedId = final.id, dateFormat = action.format) }
        publishPlacements()
    }

    override fun onCleared() {
        val closing = reader
        reader = null
        // The ViewModel's scope is already cancelled here; the document still has to be released.
        if (closing != null) viewModelScope.launch(NonCancellable) { closing.close() }
        pictures.values.forEach { it.recycle() }
        pictures.clear()
        super.onCleared()
    }

    private suspend fun place(action: SignatureOverlayAction.Place) {
        val asset = signatures.asset(action.assetId) ?: return
        val aspect = asset.widthPx.toFloat() / asset.heightPx.toFloat()
        val placed = PlacementGeometry.newPlacement(
            id = signatures.newPlacementId(),
            pageIndex = action.page,
            assetId = action.assetId,
            aspect = aspect,
            pageWidthPt = action.pageWidthPt,
            pageHeightPt = action.pageHeightPt,
        )
        val rules = rulesOf(action.page, action.pageWidthPt, action.pageHeightPt)
        val final = PlacementGeometry.snapped(placed, rules, action.pageWidthPt, action.pageHeightPt).placement
        signatures.savePlacement(SignatureOverlayModel.recordOf(final, documentId))
        stored = stored + final
        mutable.update { it.copy(sheet = SignatureSheet.NONE, selectedId = final.id) }
        publishPlacements()
    }

    private fun move(action: SignatureOverlayAction.Move) {
        val base = currentOf(action.id) ?: return
        live[action.id] = PlacementGeometry.moved(base, action.dxPt, action.dyPt, action.pageWidthPt, action.pageHeightPt)
        publishPlacements()
    }

    private fun resize(action: SignatureOverlayAction.Resize) {
        val base = currentOf(action.id) ?: return
        live[action.id] = PlacementGeometry.scaled(base, action.factor, action.pageWidthPt, action.pageHeightPt)
        publishPlacements()
    }

    private fun turn(action: SignatureOverlayAction.Turn) {
        val base = currentOf(action.id) ?: return
        live[action.id] = PlacementGeometry.rotated(base, base.rotationDegrees + action.degrees)
        publishPlacements()
    }

    private suspend fun endGesture(action: SignatureOverlayAction.EndGesture) {
        val moved = live[action.id] ?: return
        val final = if (action.snap) {
            val rules = rulesOf(moved.pageIndex, action.pageWidthPt, action.pageHeightPt)
            PlacementGeometry.snapped(moved, rules, action.pageWidthPt, action.pageHeightPt).placement
        } else {
            moved
        }
        signatures.savePlacement(SignatureOverlayModel.recordOf(final, documentId))
        // The stored copy is replaced before the live one is dropped, so the placement never flickers back to where it was.
        stored = stored.map { if (it.id == final.id) final else it }
        live.remove(action.id)
        publishPlacements()
    }

    private suspend fun remove(id: String) {
        signatures.removePlacement(id)
        stored = stored.filterNot { it.id == id }
        live.remove(id)
        mutable.update { it.copy(selectedId = if (it.selectedId == id) null else it.selectedId) }
        publishPlacements()
    }

    private suspend fun finalize() {
        if (mutable.value.writing) return
        mutable.update { it.copy(writing = true, confirming = false) }
        val outcome = try {
            // The pictures are recoloured and the PDF is rewritten off the main thread, which is where a long document stalls.
            withContext(dispatchers.default) { finalizer.finalize(documentId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            FinalizeOutcome.Failed(failure.message ?: "Unknown failure")
        }
        when (outcome) {
            is FinalizeOutcome.Written -> {
                stored = emptyList()
                live.clear()
                mutable.update { it.copy(writing = false, selectedId = null, notice = SignatureNotice.FINALIZED) }
                publishPlacements()
            }
            FinalizeOutcome.NothingPlaced -> mutable.update { it.copy(writing = false, notice = SignatureNotice.NOTHING_PLACED) }
            FinalizeOutcome.DocumentMissing,
            FinalizeOutcome.SnapshotFailed,
            is FinalizeOutcome.Failed,
            -> mutable.update { it.copy(writing = false, notice = SignatureNotice.FINALIZE_FAILED) }
        }
    }

    /** Keeps what the maker made in the library (through [SignatureSaver]), and goes back to the library with the new entry shown. */
    private suspend fun keep(kind: SignatureKind, input: MakerInput) {
        when (val outcome = saver.make(kind, input)) {
            is MakeOutcome.Kept -> {
                pictures[outcome.record.id] = withContext(dispatchers.default) { SignatureImaging.toBitmap(outcome.signature) }
                mutable.update {
                    it.copy(sheet = SignatureSheet.LIBRARY, notice = SignatureNotice.SAVED, pictures = pictures.toMap())
                }
            }
            MakeOutcome.NoInk -> notify(SignatureNotice.NO_INK)
            MakeOutcome.Unreadable -> notify(SignatureNotice.UNREADABLE)
        }
    }

    private suspend fun removeFromLibrary(assetId: String) {
        signatures.removeAsset(assetId)
        pictures.remove(assetId)?.recycle()
        mutable.update { it.copy(pictures = pictures.toMap()) }
    }

    private suspend fun loadPictures(rows: List<SignatureAssetRecord>) {
        var changed = false
        for (row in rows) {
            if (pictures.containsKey(row.id)) continue
            val decoded = withContext(dispatchers.default) {
                signatures.picture(row.id)?.let { SignatureImaging.decodePng(it) }?.let { SignatureImaging.toBitmap(it) }
            } ?: continue
            pictures[row.id] = decoded
            changed = true
        }
        if (changed) mutable.update { it.copy(pictures = pictures.toMap()) }
    }

    private fun notify(notice: SignatureNotice) {
        mutable.update { it.copy(notice = notice) }
    }

    /** The placement as it stands now: a gesture in progress if there is one, else the stored one. */
    private fun currentOf(id: String): SignaturePlacement? = live[id] ?: stored.firstOrNull { it.id == id }

    private fun publishPlacements() {
        val shown = stored.map { live[it.id] ?: it }
        mutable.update { it.copy(placements = shown) }
    }

    /** The ruled lines of a page, read from the document once. Empty when the document cannot be read. */
    private suspend fun rulesOf(page: Int, pageWidthPt: Float, pageHeightPt: Float): List<PageLine> {
        val open = readerOrOpen() ?: return emptyList()
        // Finding the rules renders the page and scans it, which is CPU work on the page's pixels, so it is not done on the main thread.
        return withContext(dispatchers.default) { open.lines(page, pageWidthPt, pageHeightPt) }
    }

    private suspend fun readerOrOpen(): PageRuleReader? = readerLock.withLock {
        reader ?: run {
            val file = files.pdfFile(documentId) ?: return@run null
            val opened = try {
                withContext(dispatchers.io) { PageRuleReader.open(engine, file) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreadable: Exception) {
                null
            }
            reader = opened
            opened
        }
    }
}
