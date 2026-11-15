// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.table

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.common.safeLaunchHandler
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.ocr.table.Table
import app.openscanner.engine.ocr.table.TableDocument
import app.openscanner.engine.ocr.table.TableEdit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A cell: where it is in the grid. */
data class CellRef(val row: Int, val column: Int)

/** What the table screen shows (M1 1.22-02). */
data class TableUiState(
    val loading: Boolean = true,
    /** True while the page is being read again for its table. */
    val reading: Boolean = false,
    /** Every table on the page, top to bottom (M1 1.22-01); [table] is the one shown. */
    val tables: List<Table> = emptyList(),
    val tableIndex: Int = 0,
    val userEdited: Boolean = false,
    /** The cell the toolbar acts on, and the cell whose text is being typed. */
    val selected: CellRef? = null,
    val editing: CellRef? = null,
    /** True when the page has no text to build a table from, or none that reads as one. */
    val empty: Boolean = false,
    /** True when a read again found no table: the table on the screen is kept, and the screen says so (A8b-022). */
    val rereadEmpty: Boolean = false,
    /**
     * True when the page could not be read (the read threw): with no table on the screen it says so in place of "no table"; with one,
     * the table is kept and the screen says the read again did not finish.
     */
    val readFailed: Boolean = false,
    /** True when the last change could not be written to the phone; the next change that is written clears it. */
    val saveFailed: Boolean = false,
    /** True when the last change took a row or a column out, and [TableAction.Undo] puts its text back. */
    val undoable: Boolean = false,
) {
    val table: Table? get() = tables.getOrNull(tableIndex)
}

sealed interface TableAction {
    data class Select(val cell: CellRef) : TableAction

    /** Shows another of the page's tables. */
    data class ShowTable(val index: Int) : TableAction

    /** Opens the selected cell's text for typing. */
    data object Edit : TableAction

    data object CloseEdit : TableAction

    data class SetText(val text: String) : TableAction

    data object AddRowBelow : TableAction

    data object AddColumnRight : TableAction

    data object DeleteRow : TableAction

    data object DeleteColumn : TableAction

    /** Throws away the cells, edits included, and reads the page's table again. */
    data object ReadAgain : TableAction

    /** Puts back the row or column the last delete took out, with its text. */
    data object Undo : TableAction
}

/**
 * One page's table: its cells to read and correct, and the structure to fix when it was read wrongly (M1 1.22-02).
 *
 * Every change is written at once to the page's `table.json` and marks it as a person's own, so reading the page again later
 * (the pipeline after a re-crop, the background reader) never replaces it; only **Read again** does, and only when asked.
 */
@AssistedInject
class TableViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted private val pageId: PageId,
    private val repository: DocumentRepository,
    private val tables: DocumentTablesStage,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(TableViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): TableViewModel = create(
            extras.get(DOCUMENT_ID) ?: error("TableViewModel needs $DOCUMENT_ID"),
            extras.get(PAGE_ID) ?: error("TableViewModel needs $PAGE_ID"),
        )

        fun create(@Assisted documentId: DocumentId, @Assisted pageId: PageId): TableViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}
        val PAGE_ID: CreationExtras.Key<PageId> = object : CreationExtras.Key<PageId> {}
        private const val TAG = "TableViewModel"
    }

    private val state = MutableStateFlow(TableUiState())
    val uiState: StateFlow<TableUiState> = state

    private var page: Page? = null

    /** The page's tables as they were before the last row or column was taken out; null when there is nothing to undo. */
    private var undoTables: List<Table>? = null

    /** Held by each table save while it writes, so the saves land in the order of the edits. */
    private val saves = Mutex()

    /** A read of the page: its record, or [failed] when the read threw (a failed read must not end the screen's coroutine). */
    private class Read(val record: TableDocument?, val failed: Boolean)

    private suspend fun read(block: suspend () -> TableDocument?): Read = try {
        Read(block(), failed = false)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        OsLog.w(TAG, "table read failed (${failure::class.simpleName})")
        Read(null, failed = true)
    }

    init {
        viewModelScope.launchSafely("TableViewModel.load") {
            val loaded = repository.page(pageId)
            page = loaded
            if (loaded == null) {
                state.update { it.copy(loading = false, empty = true) }
                return@launchSafely
            }
            val result = read { tables.currentTablesOf(loaded) }
            show(result.record, readFailed = result.failed)
        }
    }

    /**
     * Reads the page's tables again. A read that finds none keeps the table on the screen, corrections and all, and says so: it does
     * not replace the table with nothing (A8b-022). A read that fails keeps it too, and says the read did not finish.
     */
    private suspend fun readAgain(current: Page) {
        val result = read { tables.recognize(current, force = true) }
        if (result.failed) {
            state.update { it.copy(reading = false, readFailed = true) }
            return
        }
        val record = result.record
        if (record == null || record.tables.isEmpty()) {
            state.update { it.copy(reading = false, rereadEmpty = true) }
            return
        }
        show(record)
    }

    private fun show(record: TableDocument?, readFailed: Boolean = false) {
        val all = record?.tables.orEmpty()
        val table = all.firstOrNull()
        // A read again replaces the tables, so there is nothing left to put back.
        undoTables = null
        state.update {
            it.copy(
                loading = false,
                reading = false,
                tables = all,
                tableIndex = 0,
                userEdited = record?.userEdited == true,
                empty = table == null,
                selected = table?.let { _ -> CellRef(0, 0) },
                editing = null,
                readFailed = readFailed,
            )
        }
    }

    fun onAction(action: TableAction) {
        // The notes about a read that found nothing or failed last until the next thing the person does.
        if (action != TableAction.ReadAgain) {
            state.update { if (it.rereadEmpty || it.readFailed) it.copy(rereadEmpty = false, readFailed = false) else it }
        }
        when (action) {
            is TableAction.Select -> {
                // Another cell closes the editor: its text was typed for the cell the editor was opened on.
                state.update { it.copy(selected = action.cell, editing = it.editing?.takeIf { cell -> cell == action.cell }) }
            }

            is TableAction.ShowTable -> {
                state.update {
                    if (action.index !in it.tables.indices) return
                    it.copy(tableIndex = action.index, selected = CellRef(0, 0), editing = null, undoable = false)
                }
                undoTables = null
            }

            TableAction.Edit -> {
                state.update { it.copy(editing = it.selected) }
            }

            TableAction.CloseEdit -> {
                state.update { it.copy(editing = null) }
            }

            is TableAction.SetText -> {
                // The text goes into the cell the editor was opened on, not whichever cell is selected now.
                val target = state.value.editing ?: return
                change(at = target) { table, cell -> TableEdit.setText(table, cell.row, cell.column, action.text) }
                state.update { it.copy(editing = null) }
            }

            TableAction.AddRowBelow -> {
                change { table, cell -> TableEdit.insertRow(table, cell.row + 1) }
            }

            TableAction.AddColumnRight -> {
                change { table, cell -> TableEdit.insertColumn(table, cell.column + 1) }
            }

            // A row or a column taken out holds the person's text, so it can be put back with Undo.
            TableAction.DeleteRow -> {
                change(undoable = true) { table, cell -> TableEdit.deleteRow(table, cell.row) }
            }

            TableAction.DeleteColumn -> {
                change(undoable = true) { table, cell -> TableEdit.deleteColumn(table, cell.column) }
            }

            TableAction.ReadAgain -> {
                val current = page ?: return
                state.update { it.copy(reading = true) }
                viewModelScope.launchSafely("TableViewModel.readAgain") { readAgain(current) }
            }

            TableAction.Undo -> {
                val before = undoTables ?: return
                undoTables = null
                val current = state.value
                val restored = before.getOrNull(current.tableIndex) ?: return
                val selected = current.selected?.let { cell ->
                    CellRef(cell.row.coerceAtMost(restored.rows - 1), cell.column.coerceAtMost(restored.columns - 1))
                }
                state.update { it.copy(tables = before, selected = selected, undoable = false) }
                val target = page ?: return
                save(target, before)
            }
        }
    }

    /**
     * Applies [edit] to the table at [at], or at the selected cell, keeps the selection inside the result, and writes it down.
     */
    private fun change(at: CellRef? = null, undoable: Boolean = false, edit: (Table, CellRef) -> Table) {
        val current = state.value
        val table = current.table ?: return
        val cell = at ?: current.selected ?: return
        val changed = edit(table, cell)
        if (changed == table) return
        val selected = CellRef(cell.row.coerceAtMost(changed.rows - 1), cell.column.coerceAtMost(changed.columns - 1))
        // The other tables on the page are kept as they are: only the one shown changed.
        val all = current.tables.toMutableList().also { it[current.tableIndex] = changed }
        undoTables = if (undoable) current.tables else null
        state.update { it.copy(tables = all, userEdited = true, selected = selected, undoable = undoable) }
        val target = page ?: return
        save(target, all)
    }

    /** Writes [all] as the page's tables, a person's own. */
    private fun save(target: Page, all: List<Table>) {
        // Not cancelled when the person leaves the screen straight after an edit: the in-memory copy is gone with it.
        // UNDISPATCHED takes the place in [saves] now, in the order of the edits; a dispatched launch could queue its turn later.
        viewModelScope.launch(NonCancellable + safeLaunchHandler("TableViewModel.save"), start = CoroutineStart.UNDISPATCHED) {
            // One save at a time, begun in the order of the edits: two writes in flight can finish in either order, and the older
            // table would then be the one left on disk. A write that throws is logged, not allowed to end the app's scope.
            saves.withLock {
                // The write's result is read: a change that did not reach the phone is said on the screen, until a later one does.
                val saved = try {
                    tables.save(target, TableDocument(pageId = target.id.value, tables = all, userEdited = true)).isSuccess
                } catch (failure: Exception) {
                    OsLog.w(TAG, "table save failed (${failure::class.simpleName})")
                    false
                }
                state.update { it.copy(saveFailed = !saved) }
            }
        }
    }

}
