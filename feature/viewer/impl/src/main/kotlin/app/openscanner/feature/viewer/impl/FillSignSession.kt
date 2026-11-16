// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.OsLog
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormDocument
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.CombCells
import app.openscanner.engine.pdf.forms.FieldHint
import app.openscanner.engine.pdf.forms.FieldNavigation
import app.openscanner.engine.pdf.forms.FlatMarkKind
import app.openscanner.engine.pdf.forms.FlatMarks
import app.openscanner.engine.pdf.forms.FormDates
import app.openscanner.engine.pdf.forms.FormScripts
import app.openscanner.engine.pdf.forms.NearbyLabels
import app.openscanner.engine.pdf.forms.PagePlacement
import app.openscanner.engine.pdf.forms.PageSelection
import app.openscanner.engine.pdf.forms.PageWord
import app.openscanner.engine.pdf.forms.ProfileMatching
import app.openscanner.engine.pdf.forms.RecentEntries
import app.openscanner.engine.pdf.forms.pictureOverlays
import app.openscanner.engine.pdf.forms.textOverlays
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.signature.SignatureKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext

/**
 * Fill & Sign for one open PDF (M4 4.1, FR-FRM-001 to FR-FRM-005, FR-SIG-005).
 *
 * The screen sends [FillSignAction]s; this decides what they mean, writes them into the document through MuPDF, and keeps [state]
 * up to date. Every action runs in order, one at a time, so a value committed on Next is written before the next field is focused.
 *
 * What is typed into a field is kept as the [FillSignUi.draft] until it is committed. Moving to another field, leaving the mode, saving
 * and flattening all commit it first, so a field that loses focus never loses what was typed (FR-FRM-002). Form values and marks are
 * written into the open document and saved with [PdfAnnotationDocument.save]; pictures and flattening rewrite the file through
 * [FillSignLibrary], which keeps a version first.
 *
 * @param active whether Fill & Sign starts on; a session that replaces an earlier one after a file write keeps the mode it was in.
 * @param onPageWritten called with a page whose content changed, so the viewer draws that page again.
 */
internal class FillSignSession(
    private val documentId: DocumentId,
    private val forms: PdfFormDocument,
    private val annotations: PdfAnnotationDocument,
    private val pages: PdfDocument,
    private val library: FillSignLibrary,
    private val scope: CoroutineScope,
    active: Boolean,
    private val onPageWritten: (Int) -> Unit,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Called when a flatten could not replace the file: the document is then read again from the file, so the screen matches it. */
    private val onFlattenRefused: () -> Unit = {},
    /** Where the scanned values are read: background work, off the action lock, so a focus never waits for them. */
    private val scanReadContext: CoroutineContext = Dispatchers.Default,
) {
    private val mutable = MutableStateFlow(FillSignUi(active = active))

    /** What Fill & Sign shows. Updated as actions are handled. */
    val state: StateFlow<FillSignUi> = mutable.asStateFlow()

    private val lock = Mutex()

    /**
     * The actions not yet run, in the order they were sent. They run one at a time after the form is read, on [scope]; [finish]
     * runs the ones still here, since the scope stops with the screen.
     */
    private val actions = Channel<FillSignAction>(Channel.UNLIMITED)

    /**
     * A version of the file has been kept by this session. The session's writes all go into the same file, so one version, kept
     * before the first of them, is the file as it was before the session; later writes keep none of their own.
     */
    private var versionKept = false

    /**
     * True once a flatten has run on the open document. Flattening bakes the pages in place before the copy is written, so the open
     * document then holds pages the file does not: nothing more is saved from it.
     */
    private var documentStale = false

    /**
     * True once [abandon] has run: the document was replaced under the viewer, so nothing more is written from it and the actions still
     * queued are not run.
     */
    private var abandoned = false

    private var pageCount = 0
    private var scripts = FormScripts(emptyList(), emptyList())

    /**
     * The values read off the library's scans, by profile-field name, offered when the profile has none for a field. Read in the
     * background once the form has loaded (or at the first text field focused): a focus shows at once, and the suggestions come when the
     * read is done. Started at most once per session.
     */
    private var scannedRead: Deferred<Map<String, ScannedValue>>? = null

    /** The words of each page, read once for the labels beside fields. Bounded: a page not kept is read again when it is needed. */
    private val wordCache = boundedCache<Int, List<PageWord>>(WORD_CACHE_PAGES)

    /** The annotations this session wrote, as (page, id) groups: one group per tap, so an undo takes back a whole comb. */
    private val history = ArrayList<List<Pair<Int, Int>>>()

    /** Reads the form and the library, then runs the actions in the order they were sent. Called once, when the document is opened. */
    fun start() {
        scope.launch {
            lock.withLock {
                // A form that cannot be read leaves no fields, and the screen then reads as a flat document; the actions still run.
                // Left to end this coroutine, the failure would stop every action sent after it.
                try {
                    load()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    OsLog.w("FillSignSession", "the form could not be read: ${failed.javaClass.simpleName}")
                }
            }
            // Outside the action lock: the scans are read in the background, so the actions sent meanwhile are not held up by them.
            if (state.value.fields.any { it.type == FormFieldType.TEXT }) startScannedRead()
            for (action in actions) lock.withLock { if (!abandoned) reduceOrSay(action) }
        }
    }

    /**
     * Runs [action], and a failure is said rather than left to end the queue: the actions sent after it still run, as they do in [finish]. A
     * cancellation is not a failure, so it still stops the queue with the scope.
     */
    private suspend fun reduceOrSay(action: FillSignAction) {
        try {
            reduce(action)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.w("FillSignSession", "an action failed: ${failed.javaClass.simpleName}")
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
        }
    }

    /** Runs [action] after the actions before it. */
    fun onAction(action: FillSignAction) {
        actions.trySend(action)
    }

    /**
     * Leaves Fill & Sign for good: the actions still queued are run first, the draft is committed, and anything not yet written is saved,
     * as annotate mode does. Returns false when a write was refused; nothing more is written after that. It is awaited by the caller,
     * so it runs even after the scope has been cancelled.
     */
    suspend fun finish(): Boolean {
        actions.close()
        return lock.withLock { if (abandoned) true else settleLocked() }
    }

    /**
     * Writes what is unsaved, the draft included, after the actions sent before it. The session stays open: this is the save when the
     * screen stops and when the person leaves. False when a write was refused or failed; the refusal is then the message on screen, and the
     * values stay in the session, so nothing is lost while the screen is open.
     */
    suspend fun saveUnsaved(): Boolean = lock.withLock { if (abandoned) true else settleLocked() }

    /**
     * Runs the queued actions, commits the draft and saves. A failure the writes do not expect is a refused save here: it must not escape,
     * because the caller closes the document after this (a throw would end that coroutine before the document and its place are released).
     */
    private suspend fun settleLocked(): Boolean {
        while (true) {
            val action = actions.tryReceive().getOrNull() ?: break
            try {
                reduce(action)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                OsLog.w("FillSignSession", "a queued action failed on close: ${failed.javaClass.simpleName}")
            }
        }
        return try {
            val committed = commitDraftIfChanged()
            val flushed = flush()
            if (committed && !flushed) mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            committed && flushed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.w("FillSignSession", "saving did not write: ${failed.javaClass.simpleName}")
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            false
        }
    }

    /** Reads the scanned values in the background, once per session. Never throws: a read that fails offers nothing. */
    private fun startScannedRead(): Deferred<Map<String, ScannedValue>> = scannedRead ?: scope.async(scanReadContext) {
        try {
            library.scannedValues()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.w("FillSignSession", "the scans could not be read: ${failed.javaClass.simpleName}")
            emptyMap()
        }
    }.also { scannedRead = it }

    /**
     * Drops what is not yet written, without writing it. Used when the file was replaced under the viewer: the document held here is then
     * not the file, and saving it would put its old pages back over the new file. Queued actions are dropped too. True when there was
     * unsaved work to drop; nothing is counted after a flatten, whose pages are already in the file it replaced.
     */
    suspend fun abandon(): Boolean {
        actions.close()
        return lock.withLock {
            val unsaved = !documentStale && (annotations.hasUnsavedChanges() || draftPending())
            abandoned = true
            while (actions.tryReceive().isSuccess) {
                // Dropped: the document they would be written into is closing.
            }
            unsaved
        }
    }

    /** True when what is typed into the focused text field is not yet in the form. */
    private fun draftPending(): Boolean {
        val ui = state.value
        val field = ui.focused ?: return false
        return field.type == FormFieldType.TEXT && ui.draft != field.value
    }

    private suspend fun load() {
        pageCount = pages.pageCount
        val all = readFields(pageCount)
        scripts = FormScripts(all, forms.calculationOrder())
        val xfa = forms.dynamicXfa()
        val profile = library.profile()
        val pictures = readPictures()
        mutable.update {
            it.copy(
                fields = all,
                profile = profile,
                pictures = pictures,
                unsupportedFields = scripts.unsupported.size,
                dynamicXfa = xfa,
            )
        }
    }

    private suspend fun reduce(action: FillSignAction) {
        if (state.value.message != null) mutable.update { it.copy(message = null) }
        when (action) {
            is FillSignAction.Activate -> activate(action.on)
            is FillSignAction.SelectTool -> selectTool(action.tool)
            is FillSignAction.TapPage -> tapPage(action.page, action.x, action.y)
            is FillSignAction.Focus -> focus(action.fieldId)
            FillSignAction.FocusNext -> step(forward = true)
            FillSignAction.FocusPrevious -> step(forward = false)
            FillSignAction.Unfocus -> unfocus()
            is FillSignAction.Draft -> mutable.update { it.copy(draft = action.text) }
            is FillSignAction.UseValue -> mutable.update { it.copy(draft = action.value) }
            FillSignAction.Commit -> commitDraftIfChanged()
            is FillSignAction.ChooseOptions -> chooseOptions(action.values)
            is FillSignAction.SetChecked -> setChecked(action.checked)
            is FillSignAction.TypePending -> mutable.update { it.copy(pendingText = it.pendingText?.copy(text = action.text)) }
            is FillSignAction.CombCount -> combCount(action.delta)
            FillSignAction.PlacePending -> placePending()
            FillSignAction.CancelPending -> mutable.update { it.copy(pendingText = null, pendingPictures = emptyList()) }
            is FillSignAction.ChoosePicture -> mutable.update { it.copy(chosenPictureId = action.assetId) }
            is FillSignAction.SignField -> signField(action.assetId)
            is FillSignAction.SignatureMade -> signatureMade(action.assetId)
            FillSignAction.WritePictures -> writePictures()
            is FillSignAction.ApplyToPages -> askApplyToPages(action)
            FillSignAction.ConfirmApplyToPages -> confirmApplyToPages()
            FillSignAction.CancelApplyToPages -> mutable.update { it.copy(pendingApply = null) }
            FillSignAction.Undo -> undo()
            FillSignAction.ResetForm -> resetForm()
            FillSignAction.Save -> save()
            FillSignAction.Flatten -> flatten()
            is FillSignAction.ShowProfile -> mutable.update { it.copy(profileOpen = action.show) }
            is FillSignAction.SaveProfile -> saveProfile(action.values)
            is FillSignAction.ShowApply -> mutable.update { it.copy(applyOpen = action.show, pendingApply = null) }
            is FillSignAction.ShowDatePicker -> mutable.update { it.copy(datePickerOpen = action.show) }
            is FillSignAction.PickDate -> pickDate(action.year, action.month, action.day)
        }
    }

    /** The library's signatures, initials and stamps, as the tools and the apply sheet list them. */
    private suspend fun readPictures(): List<FillPictureChoice> = library.signatures().map { record ->
        FillPictureChoice(
            assetId = record.id,
            kind = SignatureKind.fromName(record.kind),
            label = record.label,
            aspect = aspectOf(record),
        )
    }

    /**
     * A signature made in the signature step is in the library now (R.14d2): the list is read again, and the new entry is chosen so the
     * next tap places it. An id the library does not list (removed meanwhile) chooses nothing.
     */
    private suspend fun signatureMade(assetId: String) {
        val pictures = readPictures()
        val made = pictures.firstOrNull { it.assetId == assetId }
        // Made while a signature field is focused, the new signature is placed in its box straight away (G-001).
        val intoField = made != null && state.value.focused?.type == FormFieldType.SIGNATURE
        mutable.update {
            it.copy(
                pictures = pictures,
                chosenPictureId = made?.assetId ?: it.chosenPictureId,
                message = if (made != null && !intoField) FillSignMessage.MADE_TAP_TO_PLACE else null,
            )
        }
        if (intoField) signField(assetId)
    }

    /**
     * Places the library signature [assetId] into the focused signature field's box (G-001): the picture is fitted inside the box with its
     * proportions kept and centred, then written into the file the way the picture step writes its pictures. A field with no box on its
     * page, or a signature the library no longer lists, places nothing and says so.
     */
    private suspend fun signField(assetId: String) {
        val ui = state.value
        val field = ui.focused?.takeIf { it.type == FormFieldType.SIGNATURE } ?: return
        val choice = ui.pictures.firstOrNull { it.assetId == assetId && it.kind == SignatureKind.SIGNATURE }
        if (choice == null) {
            mutable.update { it.copy(message = FillSignMessage.PICK_PICTURE) }
            return
        }
        val size = pageSize(field.page)
        val placement = size?.let { PagePlacement.fittingIn(field.rect, choice.aspect, it.width, it.height) }
        val png = library.picture(assetId)
        if (size == null || placement == null || png == null) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val overlays = pictureOverlays(listOf(field.page), png, placement, mapOf(field.page to (size.width to size.height)))
        if (!flush()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val written = library.drawOnFile(documentId, overlays)
        val refused = if (written) null else refusedWrite()
        mutable.update { it.copy(message = if (written) FillSignMessage.WRITTEN else refused) }
    }

    private suspend fun activate(on: Boolean) {
        if (on) {
            mutable.update { it.copy(active = true) }
            return
        }
        // A value the form refuses keeps Fill & Sign open, with the refusal on screen, so typed text is not dropped (A7c-021).
        if (!commitDraftIfChanged()) return
        mutable.update {
            it.copy(
                active = false,
                focusedId = null,
                focusedLabel = "",
                draft = "",
                suggestions = emptyList(),
                recent = emptyList(),
                pendingText = null,
                pendingPictures = emptyList(),
                applyOpen = false,
                profileOpen = false,
                datePickerOpen = false,
            )
        }
    }

    private suspend fun selectTool(tool: FillTool) {
        if (!commitDraftIfChanged()) return
        if (tool != FillTool.FIELDS) clearFocus()
        mutable.update { it.copy(tool = tool, pendingText = null) }
    }

    /** A tap on a page: a field is focused, a text box or comb is set up for its text, a mark is written, or a picture is placed. */
    private suspend fun tapPage(page: Int, x: Float, y: Float) {
        val ui = state.value
        when (ui.tool) {
            FillTool.FIELDS -> {
                val hit = ui.fields.firstOrNull { field ->
                    field.page == page && x >= field.rect.left && x <= field.rect.right && y >= field.rect.top && y <= field.rect.bottom
                }
                if (hit != null) focus(hit.id) else unfocus()
            }

            FillTool.INITIALS, FillTool.SIGNATURE -> {
                placePicture(page, x, y, ui.tool)
            }

            FillTool.TEXT, FillTool.COMB_TEXT -> {
                val kind = ui.tool.mark() ?: return
                // A mark tapped again moves its box and keeps its text and cell count; the box is drawn with that count, so a comb
                // the person set to ten cells is ten cells wherever it is placed.
                val current = ui.pendingText?.takeIf { it.tool == ui.tool }
                val count = current?.combCount ?: if (ui.tool == FillTool.COMB_TEXT) DEFAULT_COMB_CELLS else CombCells.MIN_CELLS
                val rect = FlatMarks.defaultRect(kind, x, y, count)
                val text = current?.text.orEmpty()
                mutable.update {
                    it.copy(pendingText = PendingTextMark(page = page, rect = rect, tool = ui.tool, combCount = count, text = text))
                }
            }

            FillTool.DATE -> {
                // A date mark waits for its text like a typed mark, so the picker can change the day before it is placed.
                val kind = ui.tool.mark() ?: return
                val rect = FlatMarks.defaultRect(kind, x, y)
                val mark = PendingTextMark(
                    page = page,
                    rect = rect,
                    tool = ui.tool,
                    combCount = CombCells.MIN_CELLS,
                    text = dateText(),
                )
                mutable.update { it.copy(pendingText = mark) }
            }

            FillTool.CHECK, FillTool.CROSS, FillTool.DOT, FillTool.LINE -> {
                val kind = ui.tool.mark() ?: return
                writeMarks(marksFor(ui.tool, page, FlatMarks.defaultRect(kind, x, y), CombCells.MIN_CELLS, ""))
            }
        }
    }

    private suspend fun focus(fieldId: Int) {
        if (fieldId == state.value.focusedId) return
        // A refused value keeps its field focused, so the text is not lost and the refusal stays on screen (A7c-021).
        if (!commitDraftIfChanged()) return
        val field = state.value.fields.firstOrNull { it.id == fieldId } ?: return
        showFocus(field)
    }

    /** Moves to the next or previous field, committing the one being left. Past the last field, the focus is simply left. */
    private suspend fun step(forward: Boolean) {
        val currentId = state.value.focusedId
        if (!commitDraftIfChanged()) return
        val fields = state.value.fields
        val target = if (forward) FieldNavigation.next(fields, currentId) else FieldNavigation.previous(fields, currentId)
        if (target == null) clearFocus() else showFocus(target)
    }

    private suspend fun unfocus() {
        if (!commitDraftIfChanged()) return
        clearFocus()
    }

    // The scanned values are read from the library the first time they are needed and kept for the rest of the session.

    /**
     * Shows the focus at once. The suggestions are the profile's values, plus the scanned values once their background read is done: a read
     * still running does not hold the focus, the keyboard or the draft, and it fills the suggestions in when it ends, for the field that is
     * still focused.
     */
    private suspend fun showFocus(field: PdfFormField) {
        val printed = labelOf(field)
        val text = field.type == FormFieldType.TEXT
        val profile = state.value.profile
        val pending = if (text) startScannedRead() else null
        val ready = pending?.takeIf { it.isCompleted && !it.isCancelled }?.getCompleted()
        // A password field's values are never offered again: they are not kept as recent entries (A12b-018).
        val recent = if (text && !field.password) library.recentEntries(field.name) else emptyList()
        mutable.update {
            it.copy(
                focusedId = field.id,
                focusedLabel = printed?.takeIf { label -> label.isNotBlank() } ?: field.name,
                draft = if (text) field.value else "",
                suggestions = suggestionsFor(field, printed, profile, ready.orEmpty()),
                recent = recent,
                pendingText = null,
            )
        }
        if (pending != null && ready == null) {
            scope.launch {
                val read = pending.await()
                // Only this field's suggestions are changed; what is typed in the draft is left as it is.
                mutable.update { ui ->
                    if (ui.focusedId == field.id) ui.copy(suggestions = suggestionsFor(field, printed, ui.profile, read)) else ui
                }
            }
        }
    }

    /** The suggestions for a text field: the profile first, a scanned value standing in for a profile entry that is not kept. */
    private fun suggestionsFor(
        field: PdfFormField,
        printed: String?,
        profile: Map<String, String>,
        read: Map<String, ScannedValue>,
    ): List<FillSuggestion> {
        if (field.type != FormFieldType.TEXT) return emptyList()
        val hint = FieldHint(name = field.name, tooltip = field.tooltip, label = printed.orEmpty())
        return ProfileMatching.suggest(hint).mapNotNull { suggestion ->
            val name = suggestion.field.name
            val kept = profile[name]?.takeIf { it.isNotBlank() }
            when {
                kept != null -> FillSuggestion(name, kept)
                else -> read[name]?.let { FillSuggestion(name, it.value, scanned = true, source = it.source) }
            }
        }
    }

    private fun clearFocus() {
        mutable.update { it.copy(focusedId = null, focusedLabel = "", draft = "", suggestions = emptyList(), recent = emptyList()) }
    }

    /** Commits what is typed into the focused text field, if it differs from the field. True when there is nothing to refuse. */
    private suspend fun commitDraftIfChanged(): Boolean {
        val ui = state.value
        val field = ui.focused ?: return true
        if (field.type != FormFieldType.TEXT || ui.draft == field.value) return true
        return commitText(field, ui.draft)
    }

    private suspend fun commitText(field: PdfFormField, value: String): Boolean {
        if (!FormScripts.canDraw(value)) {
            mutable.update { it.copy(message = FillSignMessage.NOT_DRAWABLE) }
            return false
        }
        if (!scripts.acceptsCommit(field, value)) {
            mutable.update { it.copy(message = FillSignMessage.REJECTED) }
            return false
        }
        val shown = scripts.displayText(field, value)
        if (!forms.setText(field.page, field.id, shown)) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return false
        }
        // The calculated fields are worked out again from the values the form now holds.
        val values = HashMap<String, String>()
        for (other in state.value.fields) {
            if (other.type == FormFieldType.TEXT) values[other.name] = other.value
        }
        values[field.name] = shown
        val changed = scripts.recalculate(values)
        val byName = state.value.fields.filter { it.type == FormFieldType.TEXT }.associateBy { it.name }
        val touched = linkedSetOf(field.page)
        for ((name, text) in changed) {
            val target = byName[name] ?: continue
            if (forms.setText(target.page, target.id, text)) touched += target.page
        }
        reloadPages(touched)
        touched.forEach(onPageWritten)
        mutable.update { it.copy(draft = shown) }
        // What is typed into a password field is never remembered, so it is never offered again (A12b-018).
        if (!field.password) rememberEntry(field.name, value)
        return true
    }

    private suspend fun rememberEntry(fieldName: String, value: String) {
        val entries = RecentEntries.remember(library.recentEntries(fieldName), value)
        library.saveRecentEntries(fieldName, entries)
        mutable.update { if (it.focused?.name == fieldName) it.copy(recent = entries) else it }
    }

    private suspend fun chooseOptions(values: List<String>) {
        val field = state.value.focused ?: return
        if (field.type != FormFieldType.COMBO_BOX && field.type != FormFieldType.LIST_BOX) return
        if (!forms.setChoice(field.page, field.id, values)) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        onPageWritten(field.page)
        reloadPages(setOf(field.page))
    }

    private suspend fun setChecked(checked: Boolean) {
        val field = state.value.focused ?: return
        if (!field.type.isButton) return
        if (!forms.setChecked(field.page, field.id, checked)) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        onPageWritten(field.page)
        reloadPages(setOf(field.page))
    }

    private fun combCount(delta: Int) {
        mutable.update { ui ->
            val pending = ui.pendingText ?: return@update ui
            val count = (pending.combCount + delta).coerceIn(CombCells.MIN_CELLS, CombCells.MAX_CELLS)
            val rect = FlatMarks.defaultRect(FlatMarkKind.COMB_TEXT, pending.rect.left, pending.rect.top, count)
            ui.copy(pendingText = pending.copy(combCount = count, rect = rect))
        }
    }

    private suspend fun placePending() {
        val pending = state.value.pendingText ?: return
        if (pending.text.isBlank()) {
            mutable.update { it.copy(message = FillSignMessage.NOTHING_PLACED) }
            return
        }
        val marks = marksFor(pending.tool, pending.page, pending.rect, pending.combCount, pending.text)
        if (writeMarks(marks)) mutable.update { it.copy(pendingText = null) }
    }

    private suspend fun placePicture(page: Int, x: Float, y: Float, tool: FillTool) {
        val ui = state.value
        val expected = if (tool == FillTool.INITIALS) SignatureKind.INITIALS else SignatureKind.SIGNATURE
        val choice = ui.pictures.firstOrNull { it.assetId == ui.chosenPictureId && it.kind == expected }
        if (choice == null) {
            mutable.update { it.copy(message = FillSignMessage.PICK_PICTURE) }
            return
        }
        val size = pageSize(page) ?: return
        val width = if (tool == FillTool.INITIALS) INITIALS_WIDTH_PT else SIGNATURE_WIDTH_PT
        val placed = PendingPicture(
            page = page,
            centreX = (x / size.width).coerceIn(0f, 1f),
            centreY = (y / size.height).coerceIn(0f, 1f),
            assetId = choice.assetId,
            widthPt = width,
            heightPt = width / choice.aspect,
        )
        mutable.update { it.copy(pendingPictures = it.pendingPictures + placed) }
    }

    /** Writes the pictures placed by tapping into the file: the marks and form values are saved first, so the copy has them too. */
    private suspend fun writePictures() {
        val pending = state.value.pendingPictures
        if (pending.isEmpty()) {
            mutable.update { it.copy(message = FillSignMessage.NOTHING_PLACED) }
            return
        }
        val overlays = ArrayList<PdfOverlay>()
        for (item in pending) {
            val png = library.picture(item.assetId)
            val size = pageSize(item.page)
            if (png == null || size == null) {
                mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
                return
            }
            overlays += pictureOverlays(
                pages = listOf(item.page),
                png = png,
                placement = PagePlacement(item.centreX, item.centreY, item.widthPt, item.heightPt),
                pageSizes = mapOf(item.page to (size.width to size.height)),
            )
        }
        // The focused field's typed value is written with the pictures, as applyToPages does (see there).
        if (!commitDraftIfChanged()) return
        if (!flush()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val written = library.drawOnFile(documentId, overlays)
        val refused = if (written) null else refusedWrite()
        mutable.update {
            if (written) {
                it.copy(pendingPictures = emptyList(), message = FillSignMessage.WRITTEN)
            } else {
                it.copy(message = refused)
            }
        }
    }

    /**
     * The message for a write the library refused. A scan with no PDF copy yet is sent to the copy step ([FillSignMessage.NEEDS_COPY]),
     * not told its file could not be written (A4c-013).
     */
    private suspend fun refusedWrite(): FillSignMessage =
        if (library.needsPdfCopy(documentId)) FillSignMessage.NEEDS_COPY else FillSignMessage.WRITE_FAILED

    /** Writes [marks] into the document as annotations. A refusal takes back what this call wrote, so the page is as it was. */
    private suspend fun writeMarks(marks: List<PdfAnnotation>): Boolean {
        if (marks.isEmpty()) return false
        val written = ArrayList<Pair<Int, Int>>()
        try {
            for (mark in marks) {
                val added = annotations.add(mark)
                written += added.page to added.id
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A refusal, or a write that failed another way: what this call wrote is taken back, so the page is as it was (A7b-007).
            for ((page, id) in written.asReversed()) annotations.remove(page, id)
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return false
        }
        history += written
        written.map { it.first }.distinct().forEach(onPageWritten)
        mutable.update { it.copy(undoable = true) }
        return true
    }

    /**
     * The first step of a stamp across pages: the page list is checked and the stamp is held, so the person sees how many pages it
     * goes on before anything is written into the file (A7b-015). Nothing is written here.
     */
    private fun askApplyToPages(action: FillSignAction.ApplyToPages) {
        val targets = PageSelection.parse(action.pages, pageCount)
        if (targets == null) {
            mutable.update { it.copy(message = FillSignMessage.NO_PAGES, pendingApply = null) }
            return
        }
        mutable.update { it.copy(pendingApply = PendingApply(action, targets.size), message = null) }
    }

    /** The confirmed stamp is written now. The hold is cleared first, so a second tap cannot write it twice. */
    private suspend fun confirmApplyToPages() {
        val pending = state.value.pendingApply ?: return
        mutable.update { it.copy(pendingApply = null) }
        applyToPages(pending.action)
    }

    private suspend fun applyToPages(action: FillSignAction.ApplyToPages) {
        val ui = state.value
        val targets = PageSelection.parse(action.pages, pageCount)
        if (targets == null) {
            mutable.update { it.copy(message = FillSignMessage.NO_PAGES) }
            return
        }
        val sizes = HashMap<Int, Pair<Float, Float>>()
        for (page in targets) {
            val size = pageSize(page) ?: continue
            sizes[page] = size.width to size.height
        }
        val overlays: List<PdfOverlay> = when (action.stamp) {
            FillStamp.INITIALS, FillStamp.SIGNATURE -> {
                val kind = action.stamp.pictureKind() ?: return
                val choice = ui.pictures.firstOrNull { it.assetId == action.pictureId && it.kind == kind }
                if (choice == null) {
                    mutable.update { it.copy(message = FillSignMessage.PICK_PICTURE) }
                    return
                }
                val png = library.picture(choice.assetId)
                if (png == null) {
                    mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
                    return
                }
                val width = if (action.stamp == FillStamp.INITIALS) INITIALS_WIDTH_PT else SIGNATURE_WIDTH_PT
                pictureOverlays(targets, png, PagePlacement(CORNER_X, CORNER_Y, width, width / choice.aspect), sizes)
            }

            FillStamp.SELF_ATTESTED, FillStamp.TRUE_COPY -> {
                val stampWords = if (action.stamp == FillStamp.SELF_ATTESTED) SELF_ATTESTED_TEXT else TRUE_COPY_TEXT
                textOverlays(
                    pages = targets,
                    text = "$stampWords  ${dateText()}",
                    placement = PagePlacement(STAMP_X, STAMP_Y, STAMP_WIDTH_PT, STAMP_HEIGHT_PT),
                    pageSizes = sizes,
                )
            }
        }
        if (overlays.isEmpty()) {
            mutable.update { it.copy(message = FillSignMessage.NO_PAGES) }
            return
        }
        // What is typed in the focused field goes into the file with the stamp, not after it: the document is reopened from the file
        // once the stamp is written, and a value left only in the open document would then be saved over the stamp.
        if (!commitDraftIfChanged()) return
        if (!flush()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val written = library.drawOnFile(documentId, overlays)
        val refused = if (written) null else refusedWrite()
        mutable.update {
            if (written) {
                it.copy(applyOpen = false, message = FillSignMessage.APPLIED)
            } else {
                it.copy(message = refused)
            }
        }
    }

    private suspend fun undo() {
        val last = history.removeLastOrNull() ?: return
        for ((page, id) in last.asReversed()) annotations.remove(page, id)
        last.map { it.first }.distinct().forEach(onPageWritten)
        mutable.update { it.copy(undoable = history.isNotEmpty()) }
    }

    private suspend fun resetForm() {
        clearFocus()
        // What is typed is saved, with a version of the file kept first, so the values a reset clears can be looked back at
        // (FR-LIB-012).
        if (!flush() || !forms.reset()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val withFields = state.value.fields.map { it.page }.toSet()
        withFields.forEach(onPageWritten)
        reloadPages(withFields)
        mutable.update { it.copy(message = FillSignMessage.RESET) }
    }

    private suspend fun save() {
        if (!commitDraftIfChanged()) return
        if (documentStale && annotations.hasUnsavedChanges()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        // The version comes first, so a file that cannot be given one is not written (FR-LIB-012).
        if (!keepVersionBeforeWrite()) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        val wrote = try {
            annotations.save()
        } catch (refused: PdfAnnotationException) {
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            return
        }
        mutable.update { it.copy(message = if (wrote) FillSignMessage.SAVED else FillSignMessage.NOTHING_TO_SAVE) }
    }

    /** Writes a flattened copy over the document: the fields and marks become part of the page content. */
    private suspend fun flatten() {
        if (!commitDraftIfChanged()) return
        val target = library.flattenedCopyTarget(documentId)
        if (target == null || !flush()) {
            target?.delete()
            val refused = if (target == null) refusedWrite() else FillSignMessage.WRITE_FAILED
            mutable.update { it.copy(message = refused) }
            return
        }
        // Flattening bakes the open document in place before the copy is written, whether or not the write then succeeds, so the
        // document is stale from here on and nothing more is saved from it (a failed flatten must not write the baked pages back).
        // The marks the undo would take back are baked in now, so the history goes with them.
        documentStale = true
        history.clear()
        mutable.update { it.copy(undoable = false) }
        if (!forms.flattenInto(target)) {
            // A copy left half made is not kept: nothing reads it, and it would sit beside the document.
            target.delete()
            mutable.update { it.copy(message = FillSignMessage.WRITE_FAILED) }
            onFlattenRefused()
            return
        }
        val replaced = library.replaceFile(documentId, target)
        mutable.update { it.copy(message = if (replaced) FillSignMessage.FLATTENED else FillSignMessage.WRITE_FAILED) }
        // The open document holds the baked pages, but the file was not replaced: it is read again from the file, so the screen matches it.
        if (!replaced) onFlattenRefused()
    }

    private suspend fun saveProfile(values: Map<String, String>) {
        library.saveProfile(values)
        val profile = library.profile()
        mutable.update { it.copy(profile = profile, profileOpen = false, message = FillSignMessage.PROFILE_SAVED) }
    }

    /** Saves the annotations and form values not yet written, with a version of the file kept first. False when either refuses. */
    private suspend fun flush(): Boolean {
        if (documentStale && annotations.hasUnsavedChanges()) return false
        if (!keepVersionBeforeWrite()) return false
        return try {
            if (annotations.hasUnsavedChanges()) annotations.save()
            true
        } catch (refused: PdfAnnotationException) {
            false
        }
    }

    /**
     * Keeps a version of the file before what is not yet written goes into it, so the file as it was can be looked back at. True when
     * nothing is unsaved, or the version is kept now or was kept earlier in this session: the version is of the file as it was before
     * the session's first write, so the writes after it do not each copy the whole file.
     */
    private suspend fun keepVersionBeforeWrite(): Boolean {
        if (!annotations.hasUnsavedChanges() || versionKept) return true
        versionKept = library.keepVersion(documentId)
        return versionKept
    }

    /** Reads the fields of [changed] again, so the screen shows what the form holds now. */
    private suspend fun reloadPages(changed: Set<Int>) {
        if (changed.isEmpty()) return
        val fresh = changed.sorted().flatMap { page -> forms.fields(page) }
        mutable.update { ui -> ui.copy(fields = ui.fields.filter { it.page !in changed } + fresh) }
    }

    private suspend fun readFields(count: Int): List<PdfFormField> = (0 until count).flatMap { page -> forms.fields(page) }

    /** The words beside a field, or null when there are none near it. */
    private suspend fun labelOf(field: PdfFormField): String? {
        val words = wordsOf(field.page)
        return NearbyLabels.labelFor(field.rect, words)
    }

    private suspend fun wordsOf(page: Int): List<PageWord> = wordCache[page] ?: run {
        val text = pages.pageText(page)
        NearbyLabels.words(text.codePoints, text.boxes).also { wordCache[page] = it }
    }

    /** The size of a page in points, or null when the page has no area. */
    private suspend fun pageSize(page: Int): PdfSize? = pages.pageSize(page).takeIf { it.width > 0f && it.height > 0f }

    /** Today's date as the text of a flat date mark or a stamp (local zone). */
    private fun dateText(): String {
        val (year, month, day) = FillDates.dayOf(nowMillis())
        return FillDates.flatText(year, month, day)
    }

    /**
     * A day picked in the date picker. The focused date field takes it in its own pattern and it is committed the way a typed value is,
     * so the form's keystroke rule decides whether it is kept. A date mark waiting to be placed takes it as its text.
     */
    private suspend fun pickDate(year: Int, month: Int, day: Int) {
        mutable.update { it.copy(datePickerOpen = false) }
        val ui = state.value
        val pending = ui.pendingText
        if (pending != null && pending.tool == FillTool.DATE) {
            mutable.update { it.copy(pendingText = pending.copy(text = FillDates.flatText(year, month, day))) }
            return
        }
        val field = ui.focused ?: return
        if (field.type != FormFieldType.TEXT) return
        val pattern = FormDates.patternOf(field)
        val text = pattern?.let { FormDates.render(year, month, day, it) }
        if (text == null) {
            mutable.update { it.copy(message = FillSignMessage.NOT_A_DATE) }
            return
        }
        mutable.update { it.copy(draft = text) }
        commitDraftIfChanged()
    }

    companion object {
        /** The width of initials on a page, in points. */
        const val INITIALS_WIDTH_PT: Float = 60f

        /** The width of a signature on a page, in points. */
        const val SIGNATURE_WIDTH_PT: Float = 140f

        /** The box of a stamp line, in points. */
        const val STAMP_WIDTH_PT: Float = 200f
        const val STAMP_HEIGHT_PT: Float = 14f

        /** Where initials and a signature go: near the bottom right corner, as a fraction of the page. */
        const val CORNER_X: Float = 0.86f
        const val CORNER_Y: Float = 0.93f

        /** Where a stamp line goes: centred near the foot of the page. */
        const val STAMP_X: Float = 0.5f
        const val STAMP_Y: Float = 0.95f

        /** How many cells a new comb has before the person changes it. */
        const val DEFAULT_COMB_CELLS: Int = 6

        /** How many pages' words are kept for the labels beside fields; a page not kept is read again when a field on it needs it. */
        private const val WORD_CACHE_PAGES: Int = 32

        /** The stamp words. The standard PDF fonts only draw printable ASCII, so these are not translated. */
        const val SELF_ATTESTED_TEXT: String = "Self-attested"
        const val TRUE_COPY_TEXT: String = "True copy"

        /** The marks a tool places, as annotations, for the tool's own geometry. */
        internal fun marksFor(tool: FillTool, page: Int, rect: PdfRect, combCount: Int, text: String): List<PdfAnnotation> = when (tool) {
            FillTool.TEXT, FillTool.DATE -> FlatMarks.text(page, rect, text)
            FillTool.COMB_TEXT -> FlatMarks.comb(page, rect, combCount, text)
            FillTool.CHECK -> listOf(FlatMarks.check(page, rect))
            FillTool.CROSS -> listOf(FlatMarks.cross(page, rect))
            FillTool.DOT -> listOf(FlatMarks.dot(page, rect))
            FillTool.LINE -> listOf(FlatMarks.line(page, rect))
            FillTool.FIELDS, FillTool.INITIALS, FillTool.SIGNATURE -> emptyList()
        }

        /** The width over the height of a library picture; a picture with no size reads as square, so its height is never infinite. */
        private fun aspectOf(record: SignatureAssetRecord): Float =
            if (record.widthPx <= 0 || record.heightPx <= 0) 1f else record.widthPx.toFloat() / record.heightPx
    }
}
