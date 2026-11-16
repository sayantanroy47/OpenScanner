// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.domain.pdf.FormDesignApi
import app.openscanner.core.domain.pdf.FormDesignOpenResult
import app.openscanner.core.domain.pdf.FormDesignSession
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.DetectionPage
import app.openscanner.engine.pdf.forms.FdfFormat
import app.openscanner.engine.pdf.forms.FieldNamer
import app.openscanner.engine.pdf.forms.FieldNavigation
import app.openscanner.engine.pdf.forms.FormDataAction
import app.openscanner.engine.pdf.forms.FormDataApplier
import app.openscanner.engine.pdf.forms.FormDataException
import app.openscanner.engine.pdf.forms.FormDataFiles
import app.openscanner.engine.pdf.forms.FormDesignProblem
import app.openscanner.engine.pdf.forms.FormDesignRules
import app.openscanner.engine.pdf.forms.FormDesignWarning
import app.openscanner.engine.pdf.forms.RuleFormFieldDetector
import app.openscanner.engine.pdf.forms.XfdfFormat
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max

/** The `CreationExtras` key the designer's document id travels under (the route's id, read back by the factory). */
internal val FORM_DESIGNER_DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

internal fun DocumentId.asFormDesignerExtras(): CreationExtras =
    MutableCreationExtras().apply { set(FORM_DESIGNER_DOCUMENT_ID, this@asFormDesignerExtras) }

/** Where opening the document stands. */
enum class DesignerStatus { LOADING, PASSWORD_REQUIRED, WRONG_PASSWORD, READY, FAILED }

/** A short result the screen shows once, after an action. */
sealed interface DesignNotice {
    data object Saved : DesignNotice

    data object Discarded : DesignNotice

    data object Deleted : DesignNotice

    data class Added(val count: Int, val skipped: Int = 0) : DesignNotice

    /** [applied] values filled; [unmatched] names the file has that the form does not; [skipped] values the form does not offer. */
    data class Imported(val applied: Int, val unmatched: Int, val skipped: Int = 0) : DesignNotice

    data object ImportInvalid : DesignNotice

    data object Exported : DesignNotice

    data object ExportFailed : DesignNotice

    data object OrderSaved : DesignNotice

    data object NothingFound : DesignNotice

    /** The designer reopened unsaved changes an earlier session kept; Save writes them, leaving without saving drops them (R11b-012). */
    data object DraftRestored : DesignNotice

    /** Unsaved changes an earlier session kept were dropped, because the file has been changed since (R11b-012). */
    data object DraftDropped : DesignNotice

    data class Failed(val reasonKey: String) : DesignNotice
}

/*
 * What the designer shows. The password is not held here: the VM keeps it for a reopen only, in memory. [draft] is the field the panel
 * edits; [pendingOptions] are the boxes of a radio group not yet made. [orderRows] are the rows of the open order sheet.
 */

/**
 * A change to the fields that Undo takes back (A12b-026). A field is found by its name, which the form keeps unique, so an undo still
 * finds it after an earlier undo has made it again under a new id.
 */
private sealed interface DesignEdit {
    /** A field or radio group was made: undo removes the field named [name] on [page]. */
    data class Made(val page: Int, val name: String) : DesignEdit

    /**
     * A field was changed and is named [name] now: undo sets it back to [before]. [id] is the widget that changed, so a radio group, whose
     * boxes share one name, gets back the box that moved and not the first box of the group (A12b-026 follow-up).
     */
    data class Changed(val page: Int, val id: Int, val name: String, val before: FormFieldSpec) : DesignEdit

    /** A field was removed: undo makes it again from [before]. */
    data class Removed(val page: Int, val before: FormFieldSpec) : DesignEdit

    /** A radio group was removed: undo makes it again from [before] with its [options]. */
    data class RadioRemoved(val page: Int, val before: FormFieldSpec, val options: List<FormRadioOption>) : DesignEdit

    /** Changes made together, such as proposals added at once: undo takes them back as one. */
    data class Batch(val edits: List<DesignEdit>) : DesignEdit
}

/** Whether the panel holds a field change not applied yet: a new field, or an edited field whose values differ from the document's. */
internal fun FormDesignerUiState.unappliedDraft(): Boolean {
    val draft = draft ?: return false
    if (draft.id == 0) return true
    val field = fields.firstOrNull { it.id == draft.id && it.page == draft.page } ?: return false
    return draft != FieldDraft.of(field)
}

/** Whether leaving the panel now would drop a change: an unapplied field, or boxes of a radio group not yet made (A12b-028). */
internal fun FormDesignerUiState.hasUnappliedChange(): Boolean = pendingOptions.isNotEmpty() || unappliedDraft()

/** The smallest a field may be made by a resize, in points, so it stays a box a finger can find. */
private const val MIN_FIELD_PT: Float = 8f

data class FormDesignerUiState(
    val title: String = "",
    val status: DesignerStatus = DesignerStatus.LOADING,
    val errorKey: String? = null,
    val pageCount: Int = 0,
    val page: Int = 0,
    val pageSize: PdfSize? = null,
    val pageImage: RenderedTile? = null,
    val fields: List<PdfFormField> = emptyList(),
    val tool: DesignTool = DesignTool.SELECT,
    val selectedId: Int? = null,
    val draft: FieldDraft? = null,
    val pendingOptions: List<PdfRect> = emptyList(),
    val problems: List<FormDesignProblem> = emptyList(),
    val warnings: List<FormDesignWarning> = emptyList(),
    val dirty: Boolean = false,
    val busy: Boolean = false,
    /** True when there is a change Undo can take back (A12b-026). */
    val undoable: Boolean = false,
    /** The page or tool change that waits for the person to say whether an unapplied change is dropped (A12b-028). */
    val leaving: FormDesignerAction? = null,
    val sheet: DesignSheet = DesignSheet.NONE,
    val orderRows: List<PdfFormField> = emptyList(),
    val proposals: List<ProposalRow> = emptyList(),
    val notice: DesignNotice? = null,
)

/** Everything the designer's screen can ask for. */
sealed interface FormDesignerAction {
    /** Opens the file with the password the person typed. */
    data class Unlock(val password: String) : FormDesignerAction

    data class GoToPage(val page: Int) : FormDesignerAction

    data class SelectTool(val tool: DesignTool) : FormDesignerAction

    /** A tap on the page, in points from the top-left corner. */
    data class Tapped(val x: Float, val y: Float) : FormDesignerAction

    /** A drag on the page, from the point it started at to where it ended, in points. */
    data class Dragged(val startX: Float, val startY: Float, val endX: Float, val endY: Float) : FormDesignerAction

    data class SelectField(val id: Int) : FormDesignerAction

    /** The panel's text changed: the whole edited draft. */
    data class EditDraft(val draft: FieldDraft) : FormDesignerAction

    data object ApplyDraft : FormDesignerAction

    data object CancelDraft : FormDesignerAction

    data object DeleteSelected : FormDesignerAction

    data object FinishRadioGroup : FormDesignerAction

    /** Drops the boxes of the radio group being made, so the person can start it again (A12b-029). */
    data object ClearRadioGroup : FormDesignerAction

    /** Takes back the last change to the fields (A12b-026). */
    data object Undo : FormDesignerAction

    /** Moves field [id] by [dxPt] and [dyPt] points, for a screen reader (A12b-027). */
    data class NudgeField(val id: Int, val dxPt: Float, val dyPt: Float) : FormDesignerAction

    /** Makes field [id] wider and taller by [dwPt] and [dhPt] points, for a screen reader (A12b-027). */
    data class ResizeField(val id: Int, val dwPt: Float, val dhPt: Float) : FormDesignerAction

    /** The person keeps editing: the page or tool change that asked is dropped (A12b-028). */
    data object KeepEditing : FormDesignerAction

    /** The person drops the unapplied change, and the page or tool change that asked goes ahead (A12b-028). */
    data object LeaveAnyway : FormDesignerAction

    data object Save : FormDesignerAction

    data object Discard : FormDesignerAction

    data class OpenSheet(val sheet: DesignSheet) : FormDesignerAction

    data object CloseSheet : FormDesignerAction

    data class MoveOrderRow(val index: Int, val delta: Int) : FormDesignerAction

    data object SortOrderByPosition : FormDesignerAction

    data object SaveOrder : FormDesignerAction

    data object Detect : FormDesignerAction

    data class SetProposal(val index: Int, val selected: Boolean) : FormDesignerAction

    data object AddProposals : FormDesignerAction

    /** Reads an FDF or XFDF file from [input] and fills the form with it. The format is told by the content. The stream is closed by the VM. */
    data class Import(val input: InputStream) : FormDesignerAction

    /** Writes the form's data to [output] as FDF or XFDF. The stream is closed by the VM. */
    data class Export(val output: OutputStream, val xfdf: Boolean) : FormDesignerAction

    /** The file the person picked to fill the form from could not be opened for reading. Nothing is changed. */
    data object ImportUnreadable : FormDesignerAction

    /** The file the person chose to write the form's data to could not be opened for writing. Nothing is written. */
    data object ExportUnwritable : FormDesignerAction

    data object DismissNotice : FormDesignerAction

    /** The screen stopped: the unsaved changes are kept in the working copy, so a process killed after this does not lose them (R11b-012). */
    data object KeepDraft : FormDesignerAction
}

/**
 * Designs one PDF's form (M4 4.2, FR-FRM-006 to FR-FRM-008): places, edits, moves and deletes fields; sets their tab and calculation
 * order; proposes the fields a form's blanks and boxes suggest; imports and exports form data. Every change is in the open document,
 * and [FormDesignerAction.Save] is the only action that writes the file.
 */
@AssistedInject
class FormDesignerViewModel(
    @Assisted private val documentId: DocumentId,
    private val api: FormDesignApi,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(FormDesignerViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): FormDesignerViewModel =
            create(extras[FORM_DESIGNER_DOCUMENT_ID] ?: error("FormDesignerViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): FormDesignerViewModel
    }

    private val screen = MutableStateFlow(FormDesignerUiState())
    val state: StateFlow<FormDesignerUiState> = screen.asStateFlow()

    private var session: FormDesignSession? = null
    private var password: String? = null

    /** How many page loads have started. A load that finishes after a newer one has started is dropped, so the last page asked for is the one shown. */
    private var pageLoads = 0

    init {
        open(password = null)
    }

    fun onAction(action: FormDesignerAction) {
        // A page or tool change, or a move to another field, would drop an edit that is not applied yet, so it waits until the person
        // decides (A12b-028, R11b-001).
        if (leavesUnapplied(action)) {
            screen.update { it.copy(leaving = action) }
            return
        }
        when (action) {
            is FormDesignerAction.Unlock -> open(action.password)

            is FormDesignerAction.GoToPage -> goToPage(action.page)

            is FormDesignerAction.SelectTool -> screen.update {
                it.copy(
                    tool = action.tool,
                    selectedId = null,
                    draft = null,
                    pendingOptions = if (action.tool == DesignTool.RADIO) it.pendingOptions else emptyList(),
                )
            }

            is FormDesignerAction.Tapped -> tapped(action.x, action.y)

            is FormDesignerAction.Dragged -> dragged(action)

            is FormDesignerAction.SelectField -> selectField(action.id)

            is FormDesignerAction.EditDraft -> editDraft(action.draft)

            FormDesignerAction.ApplyDraft -> applyDraft()

            FormDesignerAction.CancelDraft -> screen.update { it.copy(draft = null, selectedId = null, problems = emptyList()) }

            FormDesignerAction.DeleteSelected -> deleteSelected()

            FormDesignerAction.FinishRadioGroup -> finishRadioGroup()

            FormDesignerAction.ClearRadioGroup -> screen.update { it.copy(pendingOptions = emptyList()) }

            FormDesignerAction.Undo -> undo()

            is FormDesignerAction.NudgeField -> nudgeField(action)

            is FormDesignerAction.ResizeField -> resizeField(action)

            FormDesignerAction.KeepEditing -> screen.update { it.copy(leaving = null) }

            FormDesignerAction.LeaveAnyway -> leaveAnyway()

            FormDesignerAction.Save -> save()

            FormDesignerAction.Discard -> discard()

            is FormDesignerAction.OpenSheet -> openSheet(action.sheet)

            FormDesignerAction.CloseSheet -> screen.update { it.copy(sheet = DesignSheet.NONE, orderRows = emptyList()) }

            is FormDesignerAction.MoveOrderRow -> screen.update {
                it.copy(orderRows = FormDesignerModel.reordered(it.orderRows, action.index, action.delta))
            }

            FormDesignerAction.SortOrderByPosition -> screen.update {
                it.copy(orderRows = FieldNavigation.inReadingOrder(it.orderRows))
            }

            FormDesignerAction.SaveOrder -> saveOrder()

            FormDesignerAction.Detect -> detect()

            is FormDesignerAction.SetProposal -> screen.update { state ->
                state.copy(
                    proposals = state.proposals.mapIndexed { index, row ->
                        if (index == action.index) row.copy(selected = action.selected) else row
                    },
                )
            }

            FormDesignerAction.AddProposals -> addProposals()

            is FormDesignerAction.Import -> importData(action.input)

            is FormDesignerAction.Export -> exportData(action.output, action.xfdf)

            FormDesignerAction.ImportUnreadable -> screen.update { it.copy(notice = DesignNotice.ImportInvalid) }

            FormDesignerAction.ExportUnwritable -> screen.update { it.copy(notice = DesignNotice.ExportFailed) }

            FormDesignerAction.DismissNotice -> screen.update { it.copy(notice = null) }

            FormDesignerAction.KeepDraft -> keepDraft()
        }
    }

    // ------------------------------------------------------------------ opening and pages

    /** The changes made to the fields, oldest first, so Undo takes the newest back (A12b-026). */
    private val undoStack = ArrayList<DesignEdit>()

    private fun open(password: String?) {
        this.password = password
        screen.update { it.copy(status = DesignerStatus.LOADING, errorKey = null) }
        launchGuarded(onFailure = { screen.update { it.copy(status = DesignerStatus.FAILED, errorKey = REASON_FAILED) } }) {
            when (val result = api.open(documentId, password)) {
                is FormDesignOpenResult.Opened -> {
                    val opened = result.session
                    session = opened
                    // A restored draft is unsaved work the person has not put in the file, so the designer is dirty and says so.
                    val draftNotice = when {
                        opened.restoredDraft -> DesignNotice.DraftRestored
                        opened.droppedDraft -> DesignNotice.DraftDropped
                        else -> null
                    }
                    screen.update {
                        it.copy(
                            title = opened.title,
                            pageCount = opened.pageCount,
                            status = DesignerStatus.READY,
                            dirty = opened.restoredDraft,
                            notice = draftNotice ?: it.notice,
                        )
                    }
                    loadPage(0)
                }

                FormDesignOpenResult.PasswordRequired -> {
                    screen.update { it.copy(status = DesignerStatus.PASSWORD_REQUIRED) }
                }

                FormDesignOpenResult.WrongPassword -> {
                    screen.update { it.copy(status = DesignerStatus.WRONG_PASSWORD) }
                }

                is FormDesignOpenResult.Failed -> {
                    screen.update {
                        it.copy(status = DesignerStatus.FAILED, errorKey = result.reasonKey)
                    }
                }
            }
        }
    }

    private fun goToPage(page: Int) {
        val current = screen.value
        if (page == current.page || page !in 0 until current.pageCount) return
        launchGuarded { loadPage(page) }
    }

    /** Shows [page]: its size, its picture, its fields, and no selection. */
    private suspend fun loadPage(page: Int) {
        val opened = session ?: return
        val request = ++pageLoads
        val size = opened.pageSize(page)
        val image = opened.renderPage(page, RENDER_WIDTH_PX)
        val fields = opened.fields(page)
        if (request != pageLoads) return
        screen.update {
            it.copy(
                page = page,
                pageSize = size,
                pageImage = image,
                fields = fields,
                selectedId = null,
                draft = null,
                pendingOptions = emptyList(),
                problems = emptyList(),
                warnings = emptyList(),
            )
        }
    }

    /**
     * Re-reads the current page's fields after a change. The panel stays on the field [selectedId] names, or, when that id is not on the
     * page (a new radio group is named by its group, not by any option), on the first field called [selectName].
     */
    private suspend fun reloadFields(selectedId: Int?, selectName: String? = null) {
        val opened = session ?: return
        val page = screen.value.page
        val fields = opened.fields(page)
        val selected = selectedId?.let { id -> fields.firstOrNull { it.id == id } }
            ?: selectName?.let { name -> fields.firstOrNull { it.name == name } }
        screen.update {
            it.copy(
                fields = fields,
                selectedId = selected?.id,
                draft = selected?.let { field -> FieldDraft.of(field) },
                dirty = opened.hasUnsavedChanges(),
            )
        }
    }

    // ------------------------------------------------------------------ the page

    private fun tapped(x: Float, y: Float) {
        val current = screen.value
        if (!current.tool.places) {
            val hit = FormDesignerModel.hitTest(current.fields, x, y)
            screen.update { it.copy(selectedId = hit?.id, draft = hit?.let { field -> FieldDraft.of(field) }, problems = emptyList()) }
            return
        }
        val size = current.pageSize ?: return
        placeAt(current.tool, FormDesignerModel.defaultRect(current.tool, size, x, y))
    }

    private fun dragged(action: FormDesignerAction.Dragged) {
        val current = screen.value
        val size = current.pageSize ?: return
        if (current.tool.places) {
            val rect = FormDesignerModel.dragRect(action.startX, action.startY, action.endX, action.endY)
                ?: FormDesignerModel.defaultRect(current.tool, size, action.startX, action.startY)
            placeAt(current.tool, rect)
            return
        }
        val dx = action.endX - action.startX
        val dy = action.endY - action.startY
        val hit = FormDesignerModel.hitTest(current.fields, action.startX, action.startY)
        if (hit == null) return
        if (kotlin.math.abs(dx) < FormDesignerModel.MIN_DRAG_PT && kotlin.math.abs(dy) < FormDesignerModel.MIN_DRAG_PT) {
            screen.update { it.copy(selectedId = hit.id, draft = FieldDraft.of(hit), problems = emptyList()) }
            return
        }
        moveField(hit, FormDesignerModel.moved(hit.rect, dx, dy, size))
    }

    /** A new field of [tool] at [rect]: a radio option joins the group being made, any other tool opens its panel. */
    private fun placeAt(tool: DesignTool, rect: PdfRect) {
        if (tool == DesignTool.RADIO) {
            screen.update { it.copy(pendingOptions = it.pendingOptions + rect, selectedId = null, draft = null) }
            return
        }
        launchGuarded {
            val taken = takenNames(originalName = "")
            val name = FieldNamer.suggest(null, requireNotNull(tool.kind), taken)
            // The day order of the person's locale, so a new Date field reads day first where that is the custom (R11a-009).
            val draft = FieldDraft.new(tool, screen.value.page, rect, name, dayFirst = FormDesignerModel.dayFirst())
            screen.update {
                it.copy(
                    selectedId = null,
                    draft = draft,
                    problems = emptyList(),
                    warnings = FormDesignRules.warnings(draft.spec()),
                )
            }
        }
    }

    private fun selectField(id: Int) {
        val field = screen.value.fields.firstOrNull { it.id == id } ?: return
        screen.update { it.copy(selectedId = id, draft = FieldDraft.of(field), problems = emptyList(), warnings = emptyList()) }
    }

    private fun editDraft(draft: FieldDraft) {
        screen.update { it.copy(draft = draft, problems = emptyList(), warnings = FormDesignRules.warnings(draft.spec())) }
    }

    private fun moveField(field: PdfFormField, rect: PdfRect) {
        val opened = session ?: return
        launchGuarded {
            val draft = FieldDraft.of(field).copy(rect = rect)
            val ok = opened.updateField(field.page, field.id, draft.spec())
            if (ok) {
                recordEdit(DesignEdit.Changed(field.page, field.id, field.name, FormFieldSpec.of(field)))
                reloadFields(selectedId = field.id)
            } else {
                screen.update { it.copy(notice = DesignNotice.Failed(REASON_EDIT)) }
            }
        }
    }

    // ------------------------------------------------------------------ the panel

    private fun applyDraft() {
        val opened = session ?: return
        val current = screen.value
        val draft = current.draft ?: return
        val size = current.pageSize ?: return
        launchGuarded {
            screen.update { it.copy(busy = true) }
            val taken = takenNames(originalName = draft.originalName)
            if (draft.kind == FormDesignKind.RADIO_GROUP && draft.id == 0) {
                applyRadioGroup(opened, draft, current.pendingOptions, size, taken)
            } else {
                applyField(opened, draft, size, taken)
            }
            screen.update { it.copy(busy = false) }
        }
    }

    private suspend fun applyField(opened: FormDesignSession, draft: FieldDraft, size: PdfSize, taken: Set<String>) {
        val spec = draft.spec()
        val check = FormDesignRules.check(spec, size, taken)
        if (!check.ok) {
            screen.update { it.copy(problems = check.problems, warnings = check.warnings) }
            return
        }
        if (draft.id == 0) {
            val id = opened.createField(draft.page, spec)
            if (id == 0) return failWith(REASON_EDIT)
            recordEdit(DesignEdit.Made(draft.page, spec.name))
            screen.update { it.copy(notice = DesignNotice.Added(1)) }
            reloadFields(selectedId = id)
        } else {
            val before = screen.value.fields.firstOrNull { it.id == draft.id && it.page == draft.page }?.let { FormFieldSpec.of(it) }
            if (!opened.updateField(draft.page, draft.id, spec)) return failWith(REASON_EDIT)
            before?.let { recordEdit(DesignEdit.Changed(draft.page, draft.id, spec.name, it)) }
            screen.update { it.copy(notice = null) }
            reloadFields(selectedId = draft.id)
        }
        screen.update { it.copy(problems = emptyList(), warnings = check.warnings) }
    }

    private suspend fun applyRadioGroup(
        opened: FormDesignSession,
        draft: FieldDraft,
        pending: List<PdfRect>,
        size: PdfSize,
        taken: Set<String>,
    ) {
        val options = pending.mapIndexed { index, rect -> FormRadioOption(rect, "$RADIO_STATE_PREFIX${index + 1}") }
        val check = FormDesignRules.checkRadioGroup(draft.name, options, size, taken)
        if (!check.ok) {
            screen.update { it.copy(problems = check.problems) }
            return
        }
        val group = opened.createRadioGroup(
            draft.page,
            draft.name.trim(),
            draft.tooltip.trim(),
            draft.spec().flags(),
            options,
        )
        if (group == 0) return failWith(REASON_EDIT)
        recordEdit(DesignEdit.Made(draft.page, draft.name.trim()))
        screen.update { it.copy(pendingOptions = emptyList(), draft = null, notice = DesignNotice.Added(options.size)) }
        reloadFields(selectedId = null, selectName = draft.name.trim())
    }

    private fun finishRadioGroup() {
        val current = screen.value
        val first = current.pendingOptions.firstOrNull() ?: return
        if (current.pendingOptions.size < 2) return
        launchGuarded {
            val taken = takenNames(originalName = "")
            val name = FieldNamer.suggest(null, FormDesignKind.RADIO_GROUP, taken)
            screen.update { it.copy(draft = FieldDraft.new(DesignTool.RADIO, it.page, first, name), problems = emptyList()) }
        }
    }

    private fun deleteSelected() {
        val opened = session ?: return
        val draft = screen.value.draft ?: return
        if (draft.id == 0) {
            screen.update { it.copy(draft = null, selectedId = null) }
            return
        }
        launchGuarded {
            screen.update { it.copy(busy = true) }
            // A radio group is one field of several boxes, and the panel names the group: deleting it takes every box of the group, not
            // only the one that was tapped.
            val targets = if (draft.kind == FormDesignKind.RADIO_GROUP) {
                opened.allFields()
                    .filter { it.type == FormFieldType.RADIO && it.name == draft.originalName }
                    .map { it.page to it.id }
            } else {
                listOf(draft.page to draft.id)
            }
            // What the targets are before they go, so Undo can make them again (A12b-026). A deletion needs no confirmation: Undo takes it back.
            val before: DesignEdit? = if (draft.kind == FormDesignKind.RADIO_GROUP) {
                val boxes = opened.allFields().filter { it.type == FormFieldType.RADIO && it.name == draft.originalName }
                boxes.firstOrNull()?.let { first ->
                    DesignEdit.RadioRemoved(
                        first.page,
                        FormFieldSpec.of(first),
                        boxes.map { FormRadioOption(it.rect, it.onState.orEmpty()) },
                    )
                }
            } else {
                screen.value.fields.firstOrNull { it.id == draft.id && it.page == draft.page }?.let {
                    DesignEdit.Removed(it.page, FormFieldSpec.of(it))
                }
            }
            val deleted = targets.count { (page, id) -> opened.deleteField(page, id) }
            if (before != null && targets.isNotEmpty() && deleted == targets.size) recordEdit(before)
            if (targets.isNotEmpty() && deleted == targets.size) {
                screen.update { it.copy(selectedId = null, draft = null, notice = DesignNotice.Deleted) }
                reloadFields(selectedId = null)
            } else {
                // Some boxes may already have gone: the page is read again so it shows what the file holds.
                if (deleted > 0) reloadFields(selectedId = null)
                failWith(REASON_EDIT)
            }
            screen.update { it.copy(busy = false) }
        }
    }

    /** The names every field of the document uses, except [originalName], which the field being edited keeps. */
    private suspend fun takenNames(originalName: String): Set<String> {
        val opened = session ?: return emptySet()
        return opened.allFields().map { it.name }.filter { it != originalName }.toSet()
    }

    /** Whether [action] would drop a change the panel holds and the person has not applied (A12b-028, R11b-001). */
    private fun leavesUnapplied(action: FormDesignerAction): Boolean {
        val state = screen.value
        return when (action) {
            is FormDesignerAction.GoToPage, is FormDesignerAction.SelectTool -> state.hasUnappliedChange()

            // A tap, drag, selection or nudge moves the panel to another field. A placed radio box joins the boxes being made, so it
            // keeps them and does not ask.
            is FormDesignerAction.Tapped,
            is FormDesignerAction.Dragged,
            is FormDesignerAction.SelectField,
            is FormDesignerAction.NudgeField,
            is FormDesignerAction.ResizeField,
            -> state.unappliedDraft()

            else -> false
        }
    }

    /** The page or tool change the person asked for goes ahead, and the change in the panel is dropped with it (A12b-028). */
    private fun leaveAnyway() {
        val pending = screen.value.leaving ?: return
        screen.update {
            it.copy(
                leaving = null,
                draft = null,
                selectedId = null,
                pendingOptions = emptyList(),
                problems = emptyList(),
                warnings = emptyList(),
            )
        }
        onAction(pending)
    }

    private fun recordEdit(edit: DesignEdit) {
        undoStack += edit
        screen.update { it.copy(undoable = true) }
    }

    /**
     * Takes back the newest change. A change that cannot be taken back, or whose revert throws, is kept on the stack, and the notice says
     * so (A12b-026). A second tap while a revert runs waits for it, so two reverts never run over the same fields (R11b-003).
     */
    private fun undo() {
        val opened = session ?: return
        if (screen.value.busy) return
        val edit = undoStack.removeLastOrNull() ?: return
        launchGuarded {
            screen.update { it.copy(busy = true) }
            val reverted = try {
                revert(opened, edit)
            } catch (cancelled: CancellationException) {
                undoStack += edit
                throw cancelled
            } catch (failure: Exception) {
                false
            }
            if (!reverted) {
                undoStack += edit
                screen.update { it.copy(notice = DesignNotice.Failed(REASON_EDIT)) }
            }
            screen.update { it.copy(busy = false, undoable = undoStack.isNotEmpty(), selectedId = null, draft = null) }
            reloadFields(selectedId = null)
        }
    }

    /** Puts the document back the way [edit] found it. Fields are found by name, which the form keeps unique. */
    private suspend fun revert(opened: FormDesignSession, edit: DesignEdit): Boolean = when (edit) {
        is DesignEdit.Made -> {
            val boxes = opened.allFields().filter { it.page == edit.page && it.name == edit.name }
            boxes.isNotEmpty() && boxes.all { opened.deleteField(it.page, it.id) }
        }

        is DesignEdit.Changed -> {
            // The widget that changed is found by its id; a name shared by several boxes (a radio group) is never taken alone.
            val sameName = opened.allFields().filter { it.page == edit.page && it.name == edit.name }
            val field = sameName.firstOrNull { it.id == edit.id } ?: sameName.singleOrNull()
            field != null && opened.updateField(field.page, field.id, edit.before)
        }

        is DesignEdit.Removed -> {
            opened.createField(edit.page, edit.before) != 0
        }

        is DesignEdit.RadioRemoved -> {
            opened.createRadioGroup(
                edit.page,
                edit.before.name,
                edit.before.tooltip,
                edit.before.flags(),
                edit.options,
            ) != 0
        }

        is DesignEdit.Batch -> {
            edit.edits.asReversed().all { revert(opened, it) }
        }
    }

    /** A screen reader moves a field by [FormDesignerAction.NudgeField]: the same move a drag makes, kept on the page (A12b-027). */
    private fun nudgeField(action: FormDesignerAction.NudgeField) {
        val field = screen.value.fields.firstOrNull { it.id == action.id } ?: return
        val size = screen.value.pageSize ?: return
        moveField(field, FormDesignerModel.moved(field.rect, action.dxPt, action.dyPt, size))
    }

    /** A screen reader resizes a field by [FormDesignerAction.ResizeField], kept at least a few points square and on the page (A12b-027). */
    private fun resizeField(action: FormDesignerAction.ResizeField) {
        val field = screen.value.fields.firstOrNull { it.id == action.id } ?: return
        val size = screen.value.pageSize ?: return
        val rect = field.rect
        val width = (rect.width + action.dwPt).coerceIn(MIN_FIELD_PT, max(MIN_FIELD_PT, size.width - rect.left))
        val height = (rect.height + action.dhPt).coerceIn(MIN_FIELD_PT, max(MIN_FIELD_PT, size.height - rect.top))
        moveField(field, PdfRect(rect.left, rect.top, rect.left + width, rect.top + height))
    }

    private fun failWith(reasonKey: String) {
        screen.update { it.copy(notice = DesignNotice.Failed(reasonKey), busy = false) }
    }

    /**
     * Runs [block] in the ViewModel's scope. A failure the form or the file raises (the engine, a stream, a page that will not render) is
     * said as a notice, and the busy mark is let go. Nothing above this scope catches an exception, so an unguarded one ended the app, and
     * a screen left busy refused every later action. Cancellation still goes up. [onFailure] leaves the screen where the failed step left it.
     */
    private fun launchGuarded(
        onFailure: () -> Unit = { screen.update { it.copy(busy = false, notice = DesignNotice.Failed(REASON_FAILED)) } },
        block: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onFailure()
            }
        }
    }

    // ------------------------------------------------------------------ saving and discarding

    private fun save() {
        val opened = session ?: return
        launchGuarded {
            screen.update { it.copy(busy = true) }
            val result = opened.save()
            result.onSuccess {
                screen.update { it.copy(dirty = false, notice = DesignNotice.Saved) }
            }.onFailure { error ->
                screen.update { it.copy(notice = DesignNotice.Failed(error.messageKey)) }
            }
            screen.update { it.copy(busy = false) }
        }
    }

    /**
     * Keeps the unsaved changes in the working copy. The session does this as fields change too; the screen asks for it when it stops, so
     * a process the system kills after leaving the designer loses nothing that was made in it.
     */
    private fun keepDraft() {
        val opened = session ?: return
        viewModelScope.launch { opened.keepDraft() }
    }

    private fun discard() {
        val old = session ?: return
        launchGuarded {
            screen.update { it.copy(busy = true) }
            session = null
            undoStack.clear()
            // A session that will not close must not stop the reopen: the file is read again either way (R11b-004).
            runCatching { old.close() }
            open(password)
            screen.update { it.copy(notice = DesignNotice.Discarded, busy = false) }
        }
    }

    // ------------------------------------------------------------------ the sheets

    private fun openSheet(sheet: DesignSheet) {
        val opened = session ?: return
        when (sheet) {
            DesignSheet.NONE -> screen.update { it.copy(sheet = DesignSheet.NONE) }

            DesignSheet.TAB_ORDER -> screen.update { it.copy(sheet = DesignSheet.TAB_ORDER, orderRows = it.fields) }

            DesignSheet.CALCULATION -> launchGuarded {
                val calculated = FormDesignerModel.firstOfEachName(opened.allFields().filter { it.scripts.calculate != null })
                val order = FormDesignerModel.inCalculationOrder(calculated, opened.calculationOrder())
                screen.update { it.copy(sheet = DesignSheet.CALCULATION, orderRows = order) }
            }

            DesignSheet.PROPOSALS -> detect()
        }
    }

    private fun saveOrder() {
        val opened = session ?: return
        val current = screen.value
        val ids = current.orderRows.map { it.id }.distinct()
        launchGuarded {
            val ok = when (current.sheet) {
                DesignSheet.TAB_ORDER -> opened.setTabOrder(current.page, ids)
                DesignSheet.CALCULATION -> opened.setCalculationOrder(ids)
                else -> false
            }
            if (ok) {
                screen.update { it.copy(sheet = DesignSheet.NONE, orderRows = emptyList(), notice = DesignNotice.OrderSaved) }
                reloadFields(selectedId = null)
            } else {
                failWith(REASON_EDIT)
            }
        }
    }

    /** Runs the detector over the current page, and opens the proposals sheet with every proposal selected. */
    private fun detect() {
        val opened = session ?: return
        val current = screen.value
        val size = current.pageSize ?: return
        launchGuarded {
            val text = opened.pageText(current.page)
            val drawn = opened.drawnBoxes(current.page)
            val taken = takenNames(originalName = "")
            // Every word on the page is checked against every candidate box, which is enough work to stall the main thread on a dense page.
            val proposals = withContext(Dispatchers.Default) {
                RuleFormFieldDetector().detect(
                    DetectionPage(
                        page = current.page,
                        size = size,
                        text = text,
                        drawn = drawn,
                        existingBoxes = current.fields.map { it.rect },
                        takenNames = taken,
                    ),
                )
            }
            if (proposals.isEmpty()) {
                screen.update { it.copy(notice = DesignNotice.NothingFound) }
                return@launchGuarded
            }
            screen.update {
                it.copy(
                    sheet = DesignSheet.PROPOSALS,
                    proposals = proposals.map { proposal -> ProposalRow(proposal, selected = true) },
                    notice = null,
                )
            }
        }
    }

    private fun addProposals() {
        val opened = session ?: return
        val current = screen.value
        val size = current.pageSize ?: return
        val chosen = current.proposals.filter { it.selected }.map { it.proposal }
        launchGuarded {
            screen.update { it.copy(busy = true) }
            val taken = takenNames(originalName = "").toMutableSet()
            var added = 0
            var skipped = 0
            val made = ArrayList<DesignEdit>()
            for (proposal in chosen) {
                val spec = FormDesignerModel.specOf(proposal, taken)
                // A proposal the field rules refuse is counted and named in the notice, not dropped without a word (A12b-030).
                if (!FormDesignRules.check(spec, size, taken).ok) {
                    skipped++
                    continue
                }
                if (opened.createField(proposal.page, spec) != 0) {
                    added++
                    made += DesignEdit.Made(proposal.page, spec.name)
                    taken += spec.name
                } else {
                    skipped++
                }
            }
            if (made.isNotEmpty()) recordEdit(DesignEdit.Batch(made))
            screen.update {
                it.copy(
                    sheet = DesignSheet.NONE,
                    proposals = emptyList(),
                    busy = false,
                    notice = DesignNotice.Added(added, skipped),
                )
            }
            reloadFields(selectedId = null)
        }
    }

    // ------------------------------------------------------------------ form data

    private fun importData(input: InputStream) {
        val opened = session ?: run {
            input.close()
            return
        }
        launchGuarded {
            screen.update { it.copy(busy = true) }
            // A file that cannot be read, or that the parsers trip over in a way they do not report as FormDataException, is an
            // invalid import too: let out of this coroutine, it left the screen busy and every later action refused.
            // The bytes are read and parsed off the main thread: a form-data file of megabytes would stall the screen while it parsed (R11b-005).
            val entries = try {
                val bytes = withContext(Dispatchers.IO) { input.use { readCapped(it) } }
                withContext(Dispatchers.Default) {
                    FormDataFiles.read(bytes ?: throw FormDataException("The file is larger than form data can be"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                screen.update { it.copy(busy = false, notice = DesignNotice.ImportInvalid) }
                return@launchGuarded
            }
            val fields = opened.allFields()
            val plan = withContext(Dispatchers.Default) { FormDataApplier.plan(fields, entries) }
            var applied = 0
            for (action in plan.actions) {
                val written = when (action) {
                    is FormDataAction.SetText -> opened.setText(action.page, action.id, action.text)
                    is FormDataAction.SetChoice -> opened.setChoice(action.page, action.id, action.values)
                    is FormDataAction.SetChecked -> opened.setChecked(action.page, action.id, action.checked)
                }
                if (written) applied++
            }
            screen.update {
                it.copy(busy = false, notice = DesignNotice.Imported(applied, plan.unmatched.size, plan.skipped.size))
            }
            reloadFields(selectedId = null)
        }
    }

    /** The bytes of [input], or null when it holds more than [MAX_IMPORT_BYTES]: a form's data is kilobytes, not megabytes. */
    private fun readCapped(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(IMPORT_BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > MAX_IMPORT_BYTES) return null
            out.write(buffer, 0, count)
        }
    }

    private fun exportData(output: OutputStream, xfdf: Boolean) {
        val opened = session ?: run {
            output.close()
            return
        }
        launchGuarded {
            screen.update { it.copy(busy = true) }
            val entries = FormDataApplier.export(opened.allFields())
            val bytes = if (xfdf) XfdfFormat.write(entries) else FdfFormat.write(entries)
            val written = withContext(Dispatchers.IO) { runCatching { output.use { it.write(bytes) } }.isSuccess }
            screen.update { it.copy(busy = false, notice = if (written) DesignNotice.Exported else DesignNotice.ExportFailed) }
        }
    }

    override fun onCleared() {
        val closing = session
        session = null
        if (closing != null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { closing.close() }
        }
        super.onCleared()
    }

    private companion object {
        /** The width the page is drawn at, in pixels: enough to read a form on a phone, and to place a field on it. */
        const val RENDER_WIDTH_PX: Int = 900

        /** The on-state prefix of a radio option the designer makes: `Option1`, `Option2`. */
        const val RADIO_STATE_PREFIX: String = "Option"

        /** The reason a field change was refused, shown as a sentence. */
        const val REASON_EDIT: String = "form_design_edit_failed"

        /** The reason for a failure nothing else names: the screen shows its generic sentence for a key it does not know. */
        const val REASON_FAILED: String = "form_design_failed"

        /** The largest form-data file an import reads: far more than any form's values take, and short of what would strain the heap. */
        const val MAX_IMPORT_BYTES: Int = 8 * 1024 * 1024

        /** How much of an import is read at a time. */
        const val IMPORT_BUFFER_BYTES: Int = 8 * 1024
    }
}
