// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsGap
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId

/** A labelled text field in the app's field style: the same surface the share sheet's template uses. */
@Composable
internal fun PdfTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
) {
    Column(modifier.fillMaxWidth()) {
        // The label is read as the field's own description, once: the label text itself is not read a second time (R10b-012).
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.clearAndSetSemantics { },
        )
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
            decorationBox = { innerTextField -> NamedFieldDecoration(label, innerTextField) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

/**
 * The form for an encrypted document: its password, typed once, held only while this screen is open. Shown in place of the
 * tool until the file opens. A wrong password says so, and the field is kept empty for the next try.
 */
@Composable
internal fun PasswordGate(
    status: OrganizeStatus,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var password by remember { mutableStateOf("") }
    Column(modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.os_feature_pagetools_impl_password_title),
            style = MaterialTheme.typography.titleMedium,
            color = OsTheme.colors.ink,
        )
        OsGap()
        if (status == OrganizeStatus.WRONG_PASSWORD) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_password_wrong),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
            )
            OsGap()
        }
        PdfTextField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.os_feature_pagetools_impl_password_label),
            password = true,
        )
        OsGap(3)
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_password_open),
            onClick = {
                onOpen(password)
                password = ""
            },
            enabled = password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A failure message in the error colour, from the domain's reason key. */
@Composable
internal fun PdfErrorLine(reasonKey: String, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(errorTextRes(reasonKey)),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.error,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

/**
 * The creation extras of a tool's ViewModel. They carry the screen's own owner keys, which a saved state handle is made from (R10b-008,
 * R10b-014), and the document when there is one, under [PDF_DOCUMENT_ID].
 */
@Composable
internal fun rememberToolExtras(documentId: DocumentId? = null): CreationExtras {
    val owner = LocalViewModelStoreOwner.current
    val defaults = (owner as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
    return remember(owner, documentId) {
        MutableCreationExtras(defaults).apply { if (documentId != null) set(PDF_DOCUMENT_ID, documentId) }
    }
}

/** A line of muted explanation, the way the other tool screens introduce what they do. */
@Composable
internal fun PdfIntro(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

/**
 * The string resource for a reason the domain gives. An unknown key falls back to the generic message, so a new reason that
 * arrives before its text does still reads as a failure rather than as nothing.
 */
internal fun errorTextRes(reasonKey: String): Int = when (reasonKey) {
    "pdf_missing" -> R.string.os_feature_pagetools_impl_error_missing
    "pdf_unreadable" -> R.string.os_feature_pagetools_impl_error_unreadable
    "pdf_password_required" -> R.string.os_feature_pagetools_impl_error_password_required
    "pdf_wrong_password" -> R.string.os_feature_pagetools_impl_error_wrong_password
    "pdf_edit_invalid" -> R.string.os_feature_pagetools_impl_error_edit_invalid
    "pdf_edit_encrypted_rewrite" -> R.string.os_feature_pagetools_impl_error_encrypted_rewrite
    "pdf_edit_last_page" -> R.string.os_feature_pagetools_impl_error_last_page
    "pdf_insert_locked" -> R.string.os_feature_pagetools_impl_error_locked_insert
    "pdf_merge_needs_two" -> R.string.os_feature_pagetools_impl_error_merge_two
    "pdf_no_pages" -> R.string.os_feature_pagetools_impl_error_no_pages
    "pdf_range_empty", "pdf_range_invalid", "pdf_range_outside" -> R.string.os_feature_pagetools_impl_error_range
    "pdf_split_count_invalid" -> R.string.os_feature_pagetools_impl_error_split_count
    "pdf_split_target_invalid", "pdf_compress_target_invalid" -> R.string.os_feature_pagetools_impl_error_target
    "pdf_crop_invalid" -> R.string.os_feature_pagetools_impl_error_crop_invalid
    "pdf_split_no_bookmarks" -> R.string.os_feature_pagetools_impl_error_split_no_bookmarks
    "pdf_password_empty" -> R.string.os_feature_pagetools_impl_error_password_empty
    "pdf_password_too_long" -> R.string.os_feature_pagetools_impl_error_password_long
    "pdf_password_mismatch" -> R.string.os_feature_pagetools_impl_error_password_mismatch
    "pdf_write_failed", "error_pdf_create", "error_pdf_replace" -> R.string.os_feature_pagetools_impl_error_write
    "pdf_snapshot_failed", "error_snapshot" -> R.string.os_feature_pagetools_impl_error_snapshot
    "pdf_compress_prediction_failed" -> R.string.os_feature_pagetools_impl_error_prediction
    "pdf_stamp_text_unsupported" -> R.string.os_feature_pagetools_impl_error_workbench_text
    "pdf_overlay_pages_only" -> R.string.os_feature_pagetools_impl_error_workbench_overlay
    "pdf_no_source" -> R.string.os_feature_pagetools_impl_error_workbench_no_source
    "pdf_workbench_form" -> R.string.os_feature_pagetools_impl_error_workbench_form
    "pdf_workbench_watermark_form" -> R.string.os_feature_pagetools_impl_error_workbench_watermark
    "pdf_workbench_unknown_token" -> R.string.os_feature_pagetools_impl_error_workbench_unknown_token
    "pdf_workbench_grid_changed" -> R.string.os_feature_pagetools_impl_error_workbench_grid_changed
    "pdf_workbench_one_file" -> R.string.os_feature_pagetools_impl_error_workbench_one_file
    "pdf_workbench_replace_other" -> R.string.os_feature_pagetools_impl_error_workbench_replace_other
    "pdf_rasterize_encrypted" -> R.string.os_feature_pagetools_impl_error_workbench_rasterize_encrypted
    "pdf_rasterize_too_many" -> R.string.os_feature_pagetools_impl_error_workbench_rasterize_many
    "pdf_rasterize_dpi" -> R.string.os_feature_pagetools_impl_error_workbench_dpi
    "pdf_render_failed" -> R.string.os_feature_pagetools_impl_error_workbench_render
    "pdf_image_read_failed" -> R.string.os_feature_pagetools_impl_error_workbench_images
    "pdf_no_images" -> R.string.os_feature_pagetools_impl_error_workbench_no_images
    "pdf_images_undecodable" -> R.string.os_feature_pagetools_impl_error_workbench_images_undecodable
    "pdf_watermark_image_unreadable" -> R.string.os_feature_pagetools_impl_error_watermark_image
    "pdf_workbench_not_classified" -> R.string.os_feature_pagetools_impl_error_workbench_not_classified
    "pdf_workbench_nothing_to_split" -> R.string.os_feature_pagetools_impl_error_workbench_nothing_to_split
    "pdf_separators_unavailable" -> R.string.os_feature_pagetools_impl_error_workbench_separators
    "pdf_ocr_unavailable" -> R.string.os_feature_pagetools_impl_error_workbench_ocr
    "pdf_needs_copy" -> R.string.os_feature_pagetools_impl_error_needs_copy
    "pdf_copy_failed" -> R.string.os_feature_pagetools_impl_error_copy_failed
    "pdf_source_denies_assembly" -> R.string.os_feature_pagetools_impl_error_source_denies_assembly
    "pdf_merge_protected" -> R.string.os_feature_pagetools_impl_error_merge_protected
    "pdf_edit_failed" -> R.string.os_feature_pagetools_impl_error_edit_failed
    "pdf_restore_failed" -> R.string.os_feature_pagetools_impl_error_restore_failed
    "pdf_engine_unavailable" -> R.string.os_feature_pagetools_impl_error_engine
    REASON_STOPPED -> R.string.os_feature_pagetools_impl_error_stopped
    "export_format_unavailable" -> R.string.os_feature_pagetools_impl_error_export_format
    "export_pdf_document_format" -> R.string.os_feature_pagetools_impl_error_export_pdf_only
    else -> R.string.os_feature_pagetools_impl_error_generic
}
