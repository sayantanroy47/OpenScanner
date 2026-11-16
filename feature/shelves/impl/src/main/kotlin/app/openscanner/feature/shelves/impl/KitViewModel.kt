// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.kit.KitExport
import app.openscanner.core.domain.kit.KitExportMode
import app.openscanner.core.domain.kit.KitExporter
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.Kit
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.model.TrashItemId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * One kit's state: its checklist, the document on each line, and the live documents that could fill one.
 *
 * [export] is the archive just made, for the screen to hand to the share sheet; the screen clears it once shared. [deleted] becomes
 * true after the kit is removed, so the screen can leave.
 */
data class KitUiState(
    val loaded: Boolean = false,
    val kit: Kit? = null,
    val items: List<KitItem> = emptyList(),
    val documents: List<Document> = emptyList(),
    val pinned: Boolean = false,
    val exporting: Boolean = false,
    val export: KitExport? = null,
    /** The format the next export is made in: one PDF, unless the person chose separate files. */
    val exportMode: KitExportMode = KitExportMode.MERGED_PDF,
    val deleted: Boolean = false,
    /** The kit's row in Trash after a delete, which the snackbar's Undo puts back; null otherwise. */
    val trashed: TrashItemId? = null,
    val failed: Boolean = false,
    /** True when the share sheet could not be opened on the archive just made; the archive is then not offered again. */
    val shareFailed: Boolean = false,
    /** How many lines were added; the screen clears its line field when this moves (A9c-DEF03). */
    val added: Int = 0,
    /**
     * The labels of the lines the last export left out because they have no document, and of the lines whose document could not be fitted
     * under its cap. The screen names both until it is dismissed, so an export that is short of lines never looks complete.
     */
    val skipped: List<String> = emptyList(),
    val overCap: List<String> = emptyList(),
) {
    /** The live document a line is answered with, or null when the line is empty or its document is gone. */
    fun documentFor(item: KitItem): Document? = item.documentId?.let { id -> documents.firstOrNull { it.id == id } }
}

/** What the person can do on a kit. */
sealed interface KitAction {
    data class AddLine(val label: String) : KitAction

    /** Answers a line with a document, or empties it with null. */
    data class SetDocument(val item: KitItemId, val document: DocumentId?) : KitAction

    /** Sets a line's own size cap, or clears it so the kit's cap applies. */
    data class SetLineCap(val item: KitItemId, val capBytes: Long?) : KitAction

    data class RemoveLine(val item: KitItemId) : KitAction

    data class Move(val item: KitItemId, val delta: Int) : KitAction

    data class SetKitCap(val capBytes: Long?) : KitAction

    data class Rename(val name: String) : KitAction

    /** Chooses the format the next export is made in: one PDF, or separate files in a ZIP. */
    data class ChooseExportMode(val mode: KitExportMode) : KitAction

    /** Builds the kit in the chosen format. The result lands in [KitUiState.export]. */
    data object Export : KitAction

    /** The share sheet has the archive; forget it so it is not offered twice. */
    data object ExportHandled : KitAction

    /** The share sheet could not be opened for the archive; say so, and forget the archive. */
    data object ShareFailed : KitAction

    data object TogglePinned : KitAction

    data object Delete : KitAction

    data object DismissError : KitAction
}

/**
 * One application kit (M2 6.6, FR-LIB-017): the checklist, its documents, and the one-tap export.
 *
 * The export is made by [KitExporter], which fits each document under its own cap through the same "Fit under X" the share sheet uses. A line
 * with no document is left out of the archive and named in the notice, rather than failing the whole export.
 */
@AssistedInject
class KitViewModel(
    @Assisted private val kitId: KitId,
    private val kits: KitRepository,
    private val documents: DocumentRepository,
    private val tiles: HomeTileRepository,
    private val exporter: KitExporter,
    /** The one Trash (Milestone R D3): a deleted kit waits there for 30 days. */
    private val trash: TrashRepository,
) : ViewModel() {
    /** The extras key the kit's id travels under. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(KitViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): KitViewModel =
            create(extras.get(KIT_ID) ?: error("KitViewModel needs $KIT_ID"))

        fun create(@Assisted kitId: KitId): KitViewModel
    }

    private val failed = MutableStateFlow(false)
    private val shareFailed = MutableStateFlow(false)
    private val added = MutableStateFlow(0)
    private val exporting = MutableStateFlow(false)
    private val export = MutableStateFlow<KitExport?>(null)
    private val exportMode = MutableStateFlow(KitExportMode.MERGED_PDF)
    private val deleted = MutableStateFlow(false)

    /**
     * The last export as made, kept until the screen dismisses it: [export] is cleared once the share sheet has the file, but the
     * lines it left out must still be named.
     */
    private val made = MutableStateFlow<KitExport?>(null)

    /** The kit's row in Trash once deleted, read when [deleted] turns true, for the Undo the screen offers as it closes. */
    private var trashedItem: TrashItemId? = null

    /** The flags that are about the screen's own work rather than the kit's contents. */
    private data class Flags(
        val failed: Boolean,
        val shareFailed: Boolean,
        val exporting: Boolean,
        val export: KitExport?,
        val exportMode: KitExportMode,
        val deleted: Boolean,
        val added: Int = 0,
        val skipped: List<String> = emptyList(),
        val overCap: List<String> = emptyList(),
    )

    private val errors: kotlinx.coroutines.flow.Flow<Pair<Boolean, Boolean>> = combine(failed, shareFailed) { broken, unshared ->
        broken to unshared
    }

    private val flags: kotlinx.coroutines.flow.Flow<Flags> =
        combine(
            combine(errors, exporting, export, exportMode, deleted) { (broken, unshared), busy, archive, mode, gone ->
                Flags(
                    failed = broken,
                    shareFailed = unshared,
                    exporting = busy,
                    export = archive,
                    exportMode = mode,
                    deleted = gone,
                )
            },
            added,
            made,
        ) { own, saved, last -> own.copy(added = saved, skipped = last?.skipped.orEmpty(), overCap = last?.overCap.orEmpty()) }

    val state: StateFlow<KitUiState> = combine(
        kits.observeKit(kitId),
        kits.observeItems(kitId),
        documents.observeLive(),
        tiles.observeTiles(),
        flags,
    ) { kit, items, live, pins, own ->
        KitUiState(
            loaded = true,
            kit = kit,
            items = items,
            documents = live,
            pinned = pins.any { it.kind == HomeTileKind.KIT && it.targetId == kitId.value },
            exporting = own.exporting,
            export = own.export,
            exportMode = own.exportMode,
            deleted = own.deleted,
            trashed = trashedItem.takeIf { own.deleted },
            failed = own.failed,
            shareFailed = own.shareFailed,
            added = own.added,
            skipped = own.skipped,
            overCap = own.overCap,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = KitUiState(),
    )

    fun onAction(action: KitAction) {
        guardedLaunch(onFailed = {
            exporting.value = false
            failed.value = true
        }) {
            val result: OsResult<*> = when (action) {
                is KitAction.AddLine -> {
                    kits.addItem(kitId, action.label)
                }

                is KitAction.SetDocument -> {
                    kits.setItemDocument(action.item, action.document)
                }

                is KitAction.SetLineCap -> {
                    kits.setItemCap(action.item, action.capBytes)
                }

                is KitAction.RemoveLine -> {
                    kits.removeItem(action.item)
                }

                is KitAction.Move -> {
                    kits.moveItem(action.item, action.delta)
                }

                is KitAction.SetKitCap -> {
                    kits.setSizeCap(kitId, action.capBytes)
                }

                is KitAction.Rename -> {
                    kits.rename(kitId, action.name)
                }

                KitAction.Export -> {
                    // A second tap while the archive is being made waits for the first, rather than making a second archive.
                    if (exporting.value) return@guardedLaunch
                    exporting.value = true
                    made.value = null
                    try {
                        val built = exporter.export(
                            kitId,
                            state.value.kit?.name.orEmpty(),
                            state.value.kit?.sizeCapBytes,
                            exportMode.value,
                        )
                        export.value = built.getOrNull()
                        made.value = built.getOrNull()
                        failed.value = !built.isSuccess
                    } finally {
                        exporting.value = false
                    }
                    return@guardedLaunch
                }

                is KitAction.ChooseExportMode -> {
                    exportMode.value = action.mode
                    return@guardedLaunch
                }

                KitAction.ExportHandled -> {
                    export.value = null
                    return@guardedLaunch
                }

                KitAction.ShareFailed -> {
                    export.value = null
                    shareFailed.value = true
                    return@guardedLaunch
                }

                KitAction.TogglePinned -> {
                    if (state.value.pinned) {
                        tiles.unpin(HomeTileKind.KIT, kitId.value)
                    } else {
                        tiles.pin(HomeTileKind.KIT, kitId.value)
                    }
                }

                // To Trash at once (Y1 + Y2), with Undo: the documents in the kit stay where they are.
                KitAction.Delete -> {
                    val item = kits.deleteToTrash(kitId, trash)
                    trashedItem = item?.id
                    if (item != null) deleted.value = true
                    if (item != null) OsResult.success(Unit) else OsResult.failure(OsError.NotFound)
                }

                KitAction.DismissError -> {
                    failed.value = false
                    shareFailed.value = false
                    made.value = null
                    return@guardedLaunch
                }
            }
            failed.value = !result.isSuccess
            if (action is KitAction.AddLine && result.isSuccess) added.update { it + 1 }
        }
    }

    /** The snackbar's Undo after a delete: a plain suspend call, so it still puts the thing back after the screen has closed. */
    suspend fun putBack(item: TrashItemId): Boolean = trash.putBack(item)

    companion object {
        /** The extras key the kit's id travels under. */
        val KIT_ID: CreationExtras.Key<KitId> = object : CreationExtras.Key<KitId> {}

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
