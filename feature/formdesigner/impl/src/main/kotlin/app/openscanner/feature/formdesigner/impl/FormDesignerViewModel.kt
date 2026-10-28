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
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.forms.DetectionPage
import app.openscanner.engine.pdf.forms.FdfFormat
import app.openscanner.engine.pdf.forms.FieldNamer
import app.openscanner.engine.pdf.forms.FormDataApplier
import app.openscanner.engine.pdf.forms.FormDataAction
import app.openscanner.engine.pdf.forms.FormDesignProblem
import app.openscanner.engine.pdf.forms.FormDesignRules
import app.openscanner.engine.pdf.forms.FormDesignWarning
import app.openscanner.engine.pdf.forms.RuleFormFieldDetector
import app.openscanner.engine.pdf.forms.XfdfFormat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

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

    data class Added(val count: Int) : DesignNotice

    data class Imported(val applied: Int, val unmatched: Int) : DesignNotice

    data object ImportInvalid : DesignNotice

    data object Exported : DesignNotice

    data object ExportFailed : DesignNotice

    data object OrderSaved : DesignNotice

    data object NothingFound : DesignNotice

    data class Failed(val reasonKey: String) : DesignNotice
}

/**
 * What the designer shows. The password is not held here: the VM keeps it for a reopen only, in memory. [draft] is the field the panel
 * edits; [pendingOptions] are the boxes of a radio group not yet made. [orderRows] are the rows of the open order sheet.
 */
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

    data object DismissNotice : FormDesignerAction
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
            FormDesignerAction.Save -> save()
            FormDesignerAction.Discard -> discard()
            is FormDesignerAction.OpenSheet -> openSheet(action.sheet)
            FormDesignerAction.CloseSheet -> screen.update { it.copy(sheet = DesignSheet.NONE, orderRows = emptyList()) }
            is FormDesignerAction.MoveOrderRow -> screen.update {
                it.copy(orderRows = FormDesignerModel.reordered(it.orderRows, action.index, action.delta))
            }

            FormDesignerAction.SortOrderByPosition -> screen.update {
                it.copy(orderRows = it.orderRows.sortedWith(compareBy<PdfFormField>({ row -> row.rect.top }, { row -> row.rect.left })))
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
            FormDesignerAction.DismissNotice -> screen.update { it.copy(notice = null) }
        }
    }

    // ------------------------------------------------------------------ opening and pages

    private fun open(password: String?) {
        this.password = password
        screen.update { it.copy(status = DesignerStatus.LOADING, errorKey = null) }
        viewModelScope.launch {
            when (val result = api.open(documentId, password)) {
                is FormDesignOpenResult.Opened -> {
                    val opened = result.session
                    session = opened
                    screen.update {
                        it.copy(title = opened.title, pageCount = opened.pageCount, status = DesignerStatus.READY, dirty = false)
                    }
                    loadPage(0)
                }

                FormDesignOpenResult.PasswordRequired -> screen.update { it.copy(status = DesignerStatus.PASSWORD_REQUIRED) }
                FormDesignOpenResult.WrongPassword -> screen.update { it.copy(status = DesignerStatus.WRONG_PASSWORD) }
                is FormDesignOpenResult.Failed -> screen.update {
                    it.copy(status = DesignerStatus.FAILED, errorKey = result.reasonKey)
                }
            }
        }
    }

    private fun goToPage(page: Int) {
        val current = screen.value
        if (page == current.page || page !in 0 until current.pageCount) return
        viewModelScope.launch { loadPage(page) }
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
        viewModelScope.launch {
            val taken = takenNames(originalName = "")
            val name = FieldNamer.suggest(null, requireNotNull(tool.kind), taken)
            val draft = FieldDraft.new(tool, screen.value.page, rect, name)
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
        viewModelScope.launch {
            val draft = FieldDraft.of(field).copy(rect = rect)
            val ok = opened.updateField(field.page, field.id, draft.spec())
            if (ok) {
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
        viewModelScope.launch {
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
            screen.update { it.copy(notice = DesignNotice.Added(1)) }
            reloadFields(selectedId = id)
        } else {
            if (!opened.updateField(draft.page, draft.id, spec)) return failWith(REASON_EDIT)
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
        screen.update { it.copy(pendingOptions = emptyList(), draft = null, notice = DesignNotice.Added(options.size)) }
        reloadFields(selectedId = null, selectName = draft.name.trim())
    }

    private fun finishRadioGroup() {
        val current = screen.value
        val first = current.pendingOptions.firstOrNull() ?: return
        if (current.pendingOptions.size < 2) return
        viewModelScope.launch {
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
        viewModelScope.launch {
            screen.update { it.copy(busy = true) }
            if (opened.deleteField(draft.page, draft.id)) {
                screen.update { it.copy(selectedId = null, draft = null, notice = DesignNotice.Deleted) }
                reloadFields(selectedId = null)
            } else {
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

    private fun failWith(reasonKey: String) {
        screen.update { it.copy(notice = DesignNotice.Failed(reasonKey), busy = false) }
    }

    // ------------------------------------------------------------------ saving and discarding

    private fun save() {
        val opened = session ?: return
        viewModelScope.launch {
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

    private fun discard() {
        val old = session ?: return
        viewModelScope.launch {
            screen.update { it.copy(busy = true) }
            session = null
            old.close()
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
            DesignSheet.CALCULATION -> viewModelScope.launch {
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
        viewModelScope.launch {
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
        viewModelScope.launch {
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
                return@launch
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
        viewModelScope.launch {
            screen.update { it.copy(busy = true) }
            val taken = takenNames(originalName = "").toMutableSet()
            var added = 0
            for (proposal in chosen) {
                val spec = FormDesignerModel.specOf(proposal, taken)
                if (!FormDesignRules.check(spec, size, taken).ok) continue
                if (opened.createField(proposal.page, spec) != 0) {
                    added++
                    taken += spec.name
                }
            }
            screen.update {
                it.copy(sheet = DesignSheet.NONE, proposals = emptyList(), busy = false, notice = DesignNotice.Added(added))
            }
            reloadFields(selectedId = null)
        }
    }

    // ------------------------------------------------------------------ form data

    private fun importData(input: InputStream) {
        val opened = session ?: return
        viewModelScope.launch {
            screen.update { it.copy(busy = true) }
            // A file that cannot be read, or that the parsers trip over in a way they do not report as FormDataException, is an
            // invalid import too: let out of this coroutine, it left the screen busy and every later action refused.
            val entries = try {
                val bytes = withContext(Dispatchers.IO) { input.use { it.readBytes() } }
                // XFDF is XML, so its first character is `<`; anything else is read as FDF.
                val xfdf = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() }?.toInt()?.toChar() == '<'
                if (xfdf) XfdfFormat.read(bytes) else FdfFormat.read(bytes)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                screen.update { it.copy(busy = false, notice = DesignNotice.ImportInvalid) }
                return@launch
            }
            val plan = FormDataApplier.plan(opened.allFields(), entries)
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
                it.copy(busy = false, notice = DesignNotice.Imported(applied, plan.unmatched.size))
            }
            reloadFields(selectedId = null)
        }
    }

    private fun exportData(output: OutputStream, xfdf: Boolean) {
        val opened = session ?: return
        viewModelScope.launch {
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
    }
}
