// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.data.folder.FolderContents
import app.openscanner.core.designsystem.component.ButtonTone
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.documentColorSwatch
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.OcrStatus
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId

/** The sort keys in the order the sheet offers them, with the words each one is called by. */
@StringRes
internal fun SortKey.labelRes(): Int = when (this) {
    SortKey.NAME -> R.string.os_feature_library_impl_sort_name
    SortKey.CREATED -> R.string.os_feature_library_impl_sort_created
    SortKey.MODIFIED -> R.string.os_feature_library_impl_sort_modified
    SortKey.SIZE -> R.string.os_feature_library_impl_sort_size
    SortKey.PAGES -> R.string.os_feature_library_impl_sort_pages
}

/** A colour label's name, as the filter and the folder picker show it. */
@StringRes
internal fun DocumentColor.labelRes(): Int = when (this) {
    DocumentColor.SAFFRON -> R.string.os_feature_library_impl_color_saffron
    DocumentColor.CLAY -> R.string.os_feature_library_impl_color_clay
    DocumentColor.SAGE -> R.string.os_feature_library_impl_color_sage
    DocumentColor.SLATE -> R.string.os_feature_library_impl_color_slate
    DocumentColor.PLUM -> R.string.os_feature_library_impl_color_plum
}

/** A document type's name, as the type filter shows it. */
@StringRes
internal fun DocumentType.labelRes(): Int = when (this) {
    DocumentType.UNKNOWN -> R.string.os_feature_library_impl_type_unknown
    DocumentType.DOCUMENT -> R.string.os_feature_library_impl_type_document
    DocumentType.RECEIPT -> R.string.os_feature_library_impl_type_receipt
    DocumentType.ID_CARD -> R.string.os_feature_library_impl_type_id_card
    DocumentType.BOOK -> R.string.os_feature_library_impl_type_book
    DocumentType.WHITEBOARD -> R.string.os_feature_library_impl_type_whiteboard
    DocumentType.BUSINESS_CARD -> R.string.os_feature_library_impl_type_business_card
    DocumentType.BARCODE -> R.string.os_feature_library_impl_type_barcode
    DocumentType.PASSPORT -> R.string.os_feature_library_impl_type_passport
    DocumentType.PHOTO -> R.string.os_feature_library_impl_type_photo
    DocumentType.TABLE -> R.string.os_feature_library_impl_type_table
    DocumentType.EVIDENCE -> R.string.os_feature_library_impl_type_evidence
}

/** An OCR state's name, as the filter shows it (FR-LIB-003). */
@StringRes
internal fun OcrStatus.labelRes(): Int = when (this) {
    OcrStatus.NONE -> R.string.os_feature_library_impl_ocr_none
    OcrStatus.PENDING -> R.string.os_feature_library_impl_ocr_pending
    OcrStatus.DONE -> R.string.os_feature_library_impl_ocr_done
}

/** The types a person can filter by: every type a document can have, except the one nobody chose. */
internal val FilterableTypes: List<DocumentType> = DocumentType.entries.filter { it != DocumentType.UNKNOWN }

/**
 * Sort and filter, in one sheet (FR-LIB-003). Each choice applies at once; there is no Apply button to forget. A tag, colour or
 * type narrows the whole library, and the sheet says so, because that changes what "this folder" means on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(
    filter: LibraryFilter,
    sort: LibrarySort,
    tags: List<Tag>,
    onFilter: (LibraryFilter) -> Unit,
    onSort: (LibrarySort) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeading(R.string.os_feature_library_impl_sort_and_filter)
            SheetLabel(R.string.os_feature_library_impl_sort_by)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SortKey.entries.forEach { key ->
                    OsChip(
                        text = stringResource(key.labelRes()),
                        selected = sort.key == key,
                        onClick = { onSort(sort.copy(key = key)) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsChip(
                    text = stringResource(R.string.os_feature_library_impl_sort_descending),
                    selected = sort.descending,
                    onClick = { onSort(sort.copy(descending = true)) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_library_impl_sort_ascending),
                    selected = !sort.descending,
                    onClick = { onSort(sort.copy(descending = false)) },
                )
            }

            SheetLabel(R.string.os_feature_library_impl_filter_tag)
            if (tags.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_filter_no_tags),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    tags.forEach { tag ->
                        OsChip(
                            text = tag.name,
                            selected = filter.tag == tag.id,
                            onClick = {
                                onFilter(filter.copy(tag = if (filter.tag == tag.id) null else tag.id))
                            },
                        )
                    }
                }
            }

            SheetLabel(R.string.os_feature_library_impl_filter_colour)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DocumentColor.entries.forEach { color ->
                    OsChip(
                        text = stringResource(color.labelRes()),
                        swatch = documentColorSwatch(color),
                        selected = filter.color == color,
                        onClick = {
                            onFilter(filter.copy(color = if (filter.color == color) null else color))
                        },
                    )
                }
            }

            SheetLabel(R.string.os_feature_library_impl_filter_type)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterableTypes.forEach { type ->
                    OsChip(
                        text = stringResource(type.labelRes()),
                        selected = filter.type == type,
                        onClick = {
                            onFilter(filter.copy(type = if (filter.type == type) null else type))
                        },
                    )
                }
            }

            SheetLabel(R.string.os_feature_library_impl_filter_ocr)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OcrStatus.entries.forEach { status ->
                    OsChip(
                        text = stringResource(status.labelRes()),
                        selected = filter.ocr == status,
                        onClick = {
                            onFilter(filter.copy(ocr = if (filter.ocr == status) null else status))
                        },
                    )
                }
            }

            if (filter.isFiltering) {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_filter_all_folders),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_library_impl_filter_clear),
                    color = OsTheme.colors.ink,
                    onClick = { onFilter(LibraryFilter(folder = filter.folder)) },
                    enabled = filter.isFiltering,
                )
                Spacer(Modifier.weight(1f))
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_library_impl_done_action),
                    onClick = onDismiss,
                    tone = ButtonTone.INK,
                )
            }
        }
    }
}

/**
 * Adds and removes tags for the selection (FR-LIB-002, FR-LIB-004). A tag every chosen document carries starts checked; one some
 * carry starts unchecked and is left alone unless the person checks it. Apply sends only the changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TagSheet(
    tags: List<Tag>,
    selectedCounts: Map<TagId, Int>,
    selectionSize: Int,
    onApply: (add: List<TagId>, remove: List<TagId>) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (TagId) -> Unit,
    onDismiss: () -> Unit,
) {
    val everyone = remember(selectedCounts, selectionSize) {
        selectedCounts.filterValues { it == selectionSize }.keys
    }
    // The ticks the person made are kept across rotation and process death (R09b-019). They hold while the selection's own tags are the
    // ones they were made on; once those change, the ticks start again from what the documents carry, as they always did.
    var ticksEdited by rememberSaveable { mutableStateOf(false) }
    var ticksMadeOn by rememberSaveable(stateSaver = TagIdSetSaver) { mutableStateOf<Set<TagId>>(emptySet()) }
    var ticks by rememberSaveable(stateSaver = TagIdSetSaver) { mutableStateOf<Set<TagId>>(emptySet()) }
    val chosen: Set<TagId> = ticksShown(ticksEdited, ticksMadeOn, ticks, everyone)
    fun choose(next: Set<TagId>) {
        ticksEdited = true
        ticksMadeOn = everyone
        ticks = next
    }
    // Saved, not remembered: a name being typed survives the process being killed in the background (library-organise #26).
    var newName by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeading(
                pluralStringResource(R.plurals.os_feature_library_impl_tag_sheet_title, selectionSize, selectionSize),
            )
            if (tags.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_tag_none_yet),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tags.forEach { tag ->
                    OsChip(
                        text = tag.name,
                        selected = tag.id in chosen,
                        onClick = { choose(if (tag.id in chosen) chosen - tag.id else chosen + tag.id) },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.os_feature_library_impl_tag_new_hint)) },
                    modifier = Modifier.weight(1f),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_library_impl_tag_add),
                    onClick = {
                        if (newName.isNotBlank()) onCreate(newName.trim())
                        newName = ""
                    },
                )
            }
            // A tag is deleted from every document it is on; the notice that follows offers Undo, which gives it back with them.
            if (tags.isNotEmpty()) {
                SheetLabel(R.string.os_feature_library_impl_tag_delete_label)
                tags.forEach { tag ->
                    OsListRow(
                        title = tag.name,
                        modifier = Modifier.fillMaxWidth(),
                        trailing = {
                            OsIconButton(
                                icon = OsIcons.Delete,
                                contentDescription = stringResource(R.string.os_feature_library_impl_tag_delete, tag.name),
                                onClick = {
                                    choose(chosen - tag.id)
                                    onDelete(tag.id)
                                },
                            )
                        },
                    )
                }
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_library_impl_tag_apply),
                onClick = {
                    val add = (chosen - everyone).toList()
                    val remove = (everyone - chosen).toList()
                    onApply(add, remove)
                },
                tone = ButtonTone.INK,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The ticks the tag picker shows: the person's own ticks while they were made on the selection's current tags ([everyone]), else what
 * the documents carry. Pure, so the rule is tested without a screen (R09b-019).
 */
internal fun ticksShown(edited: Boolean, madeOn: Set<TagId>, ticks: Set<TagId>, everyone: Set<TagId>): Set<TagId> =
    if (edited && madeOn == everyone) ticks else everyone

/** A set of tag ids, saved as their values, so the ticks in the tag picker survive rotation and process death (R09b-019). */
private val TagIdSetSaver: Saver<Set<TagId>, List<String>> = Saver(
    save = { ids -> ids.map { it.value } },
    restore = { values -> values.map { TagId(it) }.toSet() },
)

/** One row of the folder picker: a folder and how far down the tree it sits. */
internal data class FolderRowModel(val folder: Folder, val depth: Int)

/**
 * The folders in tree order, depth first, each with its depth. [exclude] and everything below it are left out: a folder cannot
 * move into itself (FR-LIB-002).
 */
internal fun flattenFolders(all: List<Folder>, exclude: FolderId? = null): List<FolderRowModel> {
    val byParent = all.groupBy { it.parentId }
    val out = ArrayList<FolderRowModel>()
    fun visit(parent: FolderId?, depth: Int) {
        byParent[parent].orEmpty()
            .filter { it.id != exclude }
            .sortedBy { it.name.lowercase() }
            .forEach { folder ->
                out += FolderRowModel(folder, depth)
                visit(folder.id, depth + 1)
            }
    }
    visit(null, 0)
    return out
}

/**
 * Where a selection or a folder goes (FR-LIB-002, FR-LIB-004). The top level is the first row; each folder is indented by its
 * depth so the tree reads as a tree. The folder being moved is not offered, nor is the folder it already sits in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerSheet(
    folders: List<Folder>,
    current: FolderId?,
    exclude: FolderId?,
    onPick: (FolderId?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SheetHeading(R.string.os_feature_library_impl_move_sheet_title, horizontal = 20.dp)
            if (current != null) {
                OsListRow(
                    title = stringResource(R.string.os_feature_library_impl_move_top_level),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    onClick = { onPick(null) },
                )
            }
            flattenFolders(folders, exclude).forEach { row ->
                if (row.folder.id == current) return@forEach
                OsListRow(
                    title = row.folder.name,
                    subtitle = pluralStringResource(
                        R.plurals.os_feature_library_impl_folder_documents,
                        row.folder.documentCount,
                        row.folder.documentCount,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(start = (4 + row.depth * 16).dp, end = 4.dp),
                    onClick = { onPick(row.folder.id) },
                )
            }
        }
    }
}

/** A folder's name, for a new one or a rename. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NameFolderSheet(
    @StringRes title: Int,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Saved, not remembered: a folder name being typed survives a rotation, as the tag picker's new name does (library-organise #26).
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeading(title)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.os_feature_library_impl_folder_name_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_library_impl_folder_save),
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                tone = ButtonTone.INK,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Deleting a folder (Y1's row "Delete a folder"): one sheet that names the folder and counts its documents. The usual answer
 * keeps the documents and moves them up one level; the other sends them to Trash. Either is undone from the notice that follows,
 * and the safe answer keeps the folder.
 */
@Composable
internal fun DeleteFolderSheet(
    folder: Folder,
    onDelete: (FolderContents) -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmSheet(
        title = stringResource(R.string.os_feature_library_impl_delete_folder_title, folder.name),
        consequence = pluralStringResource(
            R.plurals.os_feature_library_impl_delete_folder_body,
            folder.documentCount,
            folder.documentCount,
        ),
        confirmLabel = stringResource(R.string.os_feature_library_impl_delete_folder_keep),
        keepLabel = stringResource(R.string.os_feature_library_impl_delete_folder_cancel),
        danger = false,
        onConfirm = { onDelete(FolderContents.KEEP) },
        onDismiss = onDismiss,
        extra = if (folder.documentCount > 0) {
            {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_library_impl_delete_folder_trash),
                    onClick = { onDelete(FolderContents.TRASH) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            null
        },
    )
}

/**
 * The colour label for the selection (FR-LIB-002): one of the five labels, or none. A pick applies at once, and the notice that
 * follows carries its one undo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColorSheet(
    selectionSize: Int,
    onPick: (DocumentColor?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeading(R.string.os_feature_library_impl_color_action)
            Text(
                text = pluralStringResource(R.plurals.os_feature_library_impl_selected_count, selectionSize, selectionSize),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DocumentColor.entries.forEach { color ->
                    OsChip(
                        text = stringResource(color.labelRes()),
                        swatch = documentColorSwatch(color),
                        onClick = { onPick(color) },
                    )
                }
                OsChip(
                    text = stringResource(R.string.os_feature_library_impl_color_none),
                    onClick = { onPick(null) },
                )
            }
        }
    }
}

@Composable
private fun SheetHeading(@StringRes text: Int, horizontal: Dp = 0.dp) {
    SheetHeading(stringResource(text), horizontal)
}

@Composable
private fun SheetHeading(text: String, horizontal: Dp = 0.dp) {
    Text(
        text = text,
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = horizontal, vertical = 4.dp),
    )
}

@Composable
private fun SheetLabel(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        color = OsTheme.colors.inkFaint,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 4.dp),
    )
}
