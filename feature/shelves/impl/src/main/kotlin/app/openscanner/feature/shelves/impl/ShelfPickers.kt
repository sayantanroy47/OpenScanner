// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.model.Document
import java.text.Normalizer
import java.util.Locale

/**
 * The documents a picker on a shelf offers for [query] (A9c-019): those whose title holds every word of the query, ignoring case and
 * accents, most recently changed first. A blank query offers the whole library in that order, so the common case needs no typing.
 */
internal fun pickerDocuments(documents: List<Document>, query: String): List<Document> {
    val words = foldForSearch(query).split(WHITESPACE).filter { it.isNotEmpty() }
    return documents
        .filter { document -> words.isEmpty() || foldForSearch(document.title).let { title -> words.all { it in title } } }
        .sortedByDescending { it.updatedAt }
}

/** A text folded for matching: accents taken off, lower case, so "café" and "CAFE" are the same word. */
internal fun foldForSearch(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(COMBINING_MARKS, "").lowercase(Locale.ROOT)

private val WHITESPACE = Regex("\\s+")
private val COMBINING_MARKS = Regex("\\p{Mn}+")

/** The search field at the top of a document picker. The list under it is [pickerDocuments] of the same query. */
@Composable
internal fun PickerSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        singleLine = true,
        label = { Text(stringResource(R.string.os_feature_shelves_impl_picker_search)) },
        modifier = modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp),
    )
}

/**
 * Rename, as a sheet: the name is the whole content, and Done is disabled while it is blank. The same sheet opens from a kit's or a
 * person's title (A9c-017).
 */
@Composable
internal fun ShelfRenameSheet(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_shelves_impl_rename_title),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_shelves_impl_rename_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OsPrimaryButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_done),
                onClick = { onConfirm(value.trim()) },
                enabled = value.isNotBlank(),
            )
        }
    }
}
