// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.ContactPhone
import app.openscanner.core.domain.extract.MrzData

/**
 * The confirmation sheet for a business card (M1 1.14-02): what was read, editable, and one button that hands it to the
 * Contacts app. Nothing is saved from here; the Contacts app shows the proposed contact and saves it when the person says.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactSheet(
    draft: ContactDraft?,
    reading: Boolean,
    onAdd: (ContactDraft) -> Unit,
    onShare: (ContactDraft) -> Unit,
    onReadAgain: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        ContactSheetContent(draft, reading, onAdd, onShare, onReadAgain)
    }
}

/** What the contact sheet holds, apart from the sheet itself, so it can be drawn on its own (a screenshot). */
@Composable
internal fun ContactSheetContent(
    draft: ContactDraft?,
    reading: Boolean,
    onAdd: (ContactDraft) -> Unit,
    onShare: (ContactDraft) -> Unit,
    onReadAgain: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_contact_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(4.dp))
        if (draft == null || draft.isEmpty) {
            NothingRead(
                message = stringResource(R.string.os_feature_document_impl_contact_none),
                reading = reading,
                onReadAgain = onReadAgain,
            )
        } else {
            ContactForm(draft, onAdd, onShare)
        }
    }
}

@Composable
private fun ContactForm(draft: ContactDraft, onAdd: (ContactDraft) -> Unit, onShare: (ContactDraft) -> Unit) {
    // Saved, not remembered: the person's corrections survive the process being killed in the background, not only a rotation.
    var name by rememberSaveable(draft) { mutableStateOf(draft.name) }
    var title by rememberSaveable(draft) { mutableStateOf(draft.title) }
    var company by rememberSaveable(draft) { mutableStateOf(draft.company) }
    var address by rememberSaveable(draft) { mutableStateOf(draft.address) }
    val phones = rememberSaveable(draft, saver = StringListSaver) { draft.phones.map { it.number }.toMutableStateList() }
    val emails = rememberSaveable(draft, saver = StringListSaver) { draft.emails.toMutableStateList() }
    val websites = rememberSaveable(draft, saver = StringListSaver) { draft.websites.toMutableStateList() }

    Text(
        text = stringResource(R.string.os_feature_document_impl_contact_explainer),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(12.dp))
    Field(stringResource(R.string.os_feature_document_impl_contact_name), name) { name = it }
    Field(stringResource(R.string.os_feature_document_impl_contact_job_title), title) { title = it }
    Field(stringResource(R.string.os_feature_document_impl_contact_company), company) { company = it }
    phones.forEachIndexed { i, number ->
        Field(stringResource(R.string.os_feature_document_impl_contact_phone), number) { phones[i] = it }
    }
    emails.forEachIndexed { i, email ->
        Field(stringResource(R.string.os_feature_document_impl_contact_email), email) { emails[i] = it }
    }
    websites.forEachIndexed { i, site ->
        Field(stringResource(R.string.os_feature_document_impl_contact_website), site) { websites[i] = it }
    }
    val addressLabel = stringResource(R.string.os_feature_document_impl_contact_address)
    Field(addressLabel, address, singleLine = false) { address = it }
    Spacer(Modifier.height(16.dp))
    // What the person has confirmed on the sheet, as it stands now: both actions send this, not what was read.
    fun confirmed() = ContactDraft(
        name = name.trim(),
        title = title.trim(),
        company = company.trim(),
        // The label printed beside a number survives editing the number.
        phones = phones.mapIndexedNotNull { i, number ->
            number.trim().takeIf { it.isNotEmpty() }?.let { ContactPhone(it, draft.phones[i].label) }
        },
        emails = emails.map { it.trim() }.filter { it.isNotEmpty() },
        websites = websites.map { it.trim() }.filter { it.isNotEmpty() },
        address = address.trim(),
    )
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_document_impl_contact_add),
        onClick = { onAdd(confirmed()) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    // The same card as a vCard file for the share sheet, so another phone or an address book can take it (FR-SND-017).
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_document_impl_contact_share),
        onClick = { onShare(confirmed()) },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The contact's editable list of values (numbers, addresses), kept across a process death with the rest of the form. */
private val StringListSaver = listSaver<SnapshotStateList<String>, String>(
    save = { it.toList() },
    restore = { it.toMutableStateList() },
)

@Composable
private fun Field(label: String, value: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = singleLine,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}

/**
 * The passport sheet (M1 1.14-03): the fields of the machine-readable zone, each flagged when its check digit failed.
 *
 * A flagged value is shown as it was read and marked, never corrected: a wrong digit may be the scan's fault or the
 * document's, and the person is the one who can look at the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassportSheet(
    mrz: MrzData?,
    reading: Boolean,
    onReadAgain: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        PassportSheetContent(mrz, reading, onReadAgain)
    }
}

/** What the passport sheet holds, apart from the sheet itself, so it can be drawn on its own (a screenshot). */
@Composable
internal fun PassportSheetContent(mrz: MrzData?, reading: Boolean, onReadAgain: () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_passport_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (mrz == null) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                NothingRead(
                    message = stringResource(R.string.os_feature_document_impl_passport_none),
                    reading = reading,
                    onReadAgain = onReadAgain,
                )
            }
        } else {
            PassportFields(mrz)
        }
    }
}

@Composable
private fun PassportFields(mrz: MrzData) {
    val summary = if (mrz.allValid) {
        stringResource(R.string.os_feature_document_impl_passport_all_valid)
    } else {
        pluralStringResource(
            R.plurals.os_feature_document_impl_passport_some_invalid,
            mrz.invalid.size,
            mrz.invalid.size,
        )
    }
    Text(
        text = summary,
        color = if (mrz.allValid) OsTheme.colors.inkMuted else OsTheme.colors.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    val name = listOf(mrz.givenNames, mrz.surname).filter { it.isNotEmpty() }.joinToString(" ")
    ZoneRow(R.string.os_feature_document_impl_passport_name, name, flagged = false)
    ZoneRow(R.string.os_feature_document_impl_passport_number, mrz.documentNumber, mrz.isFlagged("documentNumber"))
    ZoneRow(R.string.os_feature_document_impl_passport_nationality, mrz.nationality, flagged = false)
    ZoneRow(R.string.os_feature_document_impl_passport_birth, mrz.birthDateText, mrz.isFlagged("birthDate"))
    ZoneRow(R.string.os_feature_document_impl_passport_sex, mrz.sex, flagged = false)
    ZoneRow(R.string.os_feature_document_impl_passport_expiry, mrz.expiryDateText, mrz.isFlagged("expiryDate"))
    ZoneRow(R.string.os_feature_document_impl_passport_issuer, mrz.issuingState, flagged = false)
    ZoneRow(R.string.os_feature_document_impl_passport_code, mrz.documentCode, flagged = false)
    if (mrz.optionalData.isNotEmpty()) {
        ZoneRow(R.string.os_feature_document_impl_passport_optional, mrz.optionalData, mrz.isFlagged("personalNumber"))
    }
}

@Composable
private fun ZoneRow(label: Int, value: String, flagged: Boolean) {
    OsListRow(
        title = stringResource(label),
        subtitle = if (flagged) stringResource(R.string.os_feature_document_impl_passport_check_failed) else null,
        // The row's own 16 dp inset and these 4 line its label up with the sheet's title and summary at 20.
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        trailing = {
            Text(
                text = value,
                color = if (flagged) OsTheme.colors.error else OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun NothingRead(message: String, reading: Boolean, onReadAgain: () -> Unit) {
    Text(
        text = message,
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(12.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_document_impl_fields_read_again),
        onClick = onReadAgain,
        enabled = !reading,
        modifier = Modifier.fillMaxWidth(),
    )
}
