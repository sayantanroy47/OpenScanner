// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.domain.money.WarrantyStatus
import app.openscanner.core.domain.money.WarrantyStatuses
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadCheck
import java.io.File
import java.time.LocalDate

/** The name a category is shown under: the resource for a built-in one, the typed name for one the person made. */
fun categoryLabel(context: Context, category: ExpenseCategory): String =
    category.builtInKey?.let { key -> builtInCategoryRes(key)?.let { context.getString(it) } } ?: category.name

/** [categoryLabel] for a composable: the same name, read from the current context. */
@Composable
internal fun categoryLabel(category: ExpenseCategory): String = categoryLabel(LocalContext.current, category)

/** The string resource of a built-in category key, or null for a key this build does not name. */
internal fun builtInCategoryRes(key: String): Int? = when (key) {
    "travel" -> R.string.os_feature_money_impl_category_travel
    "meals" -> R.string.os_feature_money_impl_category_meals
    "office" -> R.string.os_feature_money_impl_category_office
    "utilities" -> R.string.os_feature_money_impl_category_utilities
    "health" -> R.string.os_feature_money_impl_category_health
    "other" -> R.string.os_feature_money_impl_category_other
    else -> null
}

/** The string resource naming a required field in a check, by the field's name in the read; null for a name this build does not know. */
internal fun checkFieldRes(detail: String?): Int? = when (detail) {
    "total" -> R.string.os_feature_money_impl_check_required_total

    "date" -> R.string.os_feature_money_impl_check_required_date

    "vendor" -> R.string.os_feature_money_impl_check_required_vendor

    "number" -> R.string.os_feature_money_impl_check_required_number

    "issued" -> R.string.os_feature_money_impl_check_required_issued

    "currency" -> R.string.os_feature_money_impl_check_required_currency

    "seller" -> R.string.os_feature_money_impl_check_required_seller

    "buyer" -> R.string.os_feature_money_impl_check_required_buyer

    "grandTotal" -> R.string.os_feature_money_impl_check_required_grand_total

    "amountDue" -> R.string.os_feature_money_impl_check_required_amount_due

    "buyerReference" -> R.string.os_feature_money_impl_check_required_buyer_reference

    // A payment code's check names the payee account, which the read screen shows under this label too.
    "payee" -> R.string.os_feature_money_impl_read_field_payee

    else -> null
}

/** Where a read came from, as the person reads it. */
internal fun sourceRes(source: FinancialSource): Int = when (source) {
    FinancialSource.OCR -> R.string.os_feature_money_impl_source_ocr
    FinancialSource.UPI -> R.string.os_feature_money_impl_source_upi
    FinancialSource.EPC -> R.string.os_feature_money_impl_source_epc
    FinancialSource.SWISS_QR -> R.string.os_feature_money_impl_source_swiss
    FinancialSource.E_INVOICE -> R.string.os_feature_money_impl_source_einvoice
    FinancialSource.GST_QR -> R.string.os_feature_money_impl_source_gst
}

/** The line a check shows: what it checked. A required-field check names the field it was about. */
@Composable
internal fun checkText(check: ReadCheck): String = when (check.rule) {
    CheckRule.LINES_SUM -> {
        stringResource(R.string.os_feature_money_impl_check_lines_sum)
    }

    CheckRule.TOTAL_ADDS_UP -> {
        stringResource(R.string.os_feature_money_impl_check_total_adds_up)
    }

    CheckRule.TAX_BREAKDOWN_SUMS -> {
        stringResource(R.string.os_feature_money_impl_check_tax_breakdown)
    }

    CheckRule.IDENTIFIER_FORMAT -> {
        stringResource(R.string.os_feature_money_impl_check_identifier_format)
    }

    CheckRule.REQUIRED_FIELD -> {
        val field = checkFieldRes(check.detail)?.let { stringResource(it) } ?: check.detail.orEmpty()
        stringResource(R.string.os_feature_money_impl_check_required, field)
    }
}

/** The words the report and claim PDFs are written with, in the person's language. */
@Composable
internal fun reportLabels(): ReportLabels = ReportLabels(
    reportHeading = stringResource(R.string.os_feature_money_impl_pdf_report_heading),
    period = stringResource(R.string.os_feature_money_impl_pdf_period),
    entries = stringResource(R.string.os_feature_money_impl_pdf_entries),
    totals = stringResource(R.string.os_feature_money_impl_pdf_totals),
    date = stringResource(R.string.os_feature_money_impl_pdf_date),
    vendor = stringResource(R.string.os_feature_money_impl_pdf_vendor),
    category = stringResource(R.string.os_feature_money_impl_pdf_category),
    amount = stringResource(R.string.os_feature_money_impl_pdf_amount),
    warrantyHeading = stringResource(R.string.os_feature_money_impl_pdf_warranty_heading),
    product = stringResource(R.string.os_feature_money_impl_pdf_product),
    model = stringResource(R.string.os_feature_money_impl_pdf_model),
    serial = stringResource(R.string.os_feature_money_impl_pdf_serial),
    purchased = stringResource(R.string.os_feature_money_impl_pdf_purchased),
    months = stringResource(R.string.os_feature_money_impl_pdf_months),
    expires = stringResource(R.string.os_feature_money_impl_pdf_expires),
    status = stringResource(R.string.os_feature_money_impl_pdf_status),
    statusActive = stringResource(R.string.os_feature_money_impl_pdf_status_active),
    statusSoon = stringResource(R.string.os_feature_money_impl_pdf_status_soon),
    statusExpired = stringResource(R.string.os_feature_money_impl_pdf_status_expired),
    item = stringResource(R.string.os_feature_money_impl_pdf_item),
    detail = stringResource(R.string.os_feature_money_impl_pdf_detail),
    receipt = stringResource(R.string.os_feature_money_impl_pdf_receipt),
    photo = stringResource(R.string.os_feature_money_impl_pdf_photo),
    linked = stringResource(R.string.os_feature_money_impl_pdf_linked),
    notLinked = stringResource(R.string.os_feature_money_impl_pdf_not_linked),
    generated = stringResource(R.string.os_feature_money_impl_pdf_generated),
    receipts = stringResource(R.string.os_feature_money_impl_pdf_receipts),
    tax = stringResource(R.string.os_feature_money_impl_pdf_tax),
    currency = stringResource(R.string.os_feature_money_impl_pdf_currency),
    note = stringResource(R.string.os_feature_money_impl_pdf_note),
)

/** The name of a warranty's status, as the screens show it. */
@Composable
internal fun statusText(status: WarrantyStatus): String = when (status) {
    WarrantyStatus.ACTIVE -> stringResource(R.string.os_feature_money_impl_status_active)
    WarrantyStatus.EXPIRING_SOON -> stringResource(R.string.os_feature_money_impl_status_soon)
    WarrantyStatus.EXPIRED -> stringResource(R.string.os_feature_money_impl_status_expired)
}

/** A share intent for one file in the share folder, through the app's FileProvider, with a read grant that lasts only as long as the share. */
internal fun shareIntent(context: Context, path: String, mime: String): Intent {
    val uri: Uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, File(path))
    return Intent.createChooser(
        Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        null,
    )
}

/**
 * An insert into the calendar of an all-day event on [date], titled [title]. Opening the calendar is the person's tap: nothing is
 * scheduled until they confirm the event there.
 */
internal fun calendarIntent(title: String, date: LocalDate): Intent = Intent(Intent.ACTION_INSERT)
    .setData(CalendarContract.Events.CONTENT_URI)
    .putExtra(CalendarContract.Events.TITLE, title)
    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, WarrantyStatuses.allDayMillis(date))
    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, WarrantyStatuses.allDayMillis(date.plusDays(1)))

/** The document picker: the library's documents by title, and a way back out of the list. */
@Composable
internal fun DocumentPicker(
    documents: List<Document>,
    onPick: (DocumentId) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_pick_title))
        if (documents.isEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_money_impl_pick_empty),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(documents, key = { it.id.value }) { document ->
                    OsListRow(
                        title = document.title,
                        onClick = { onPick(document.id) },
                    )
                }
            }
        }
        OsTextButton(text = stringResource(R.string.os_feature_money_impl_back), onClick = onClose)
    }
}

private const val FILE_PROVIDER_SUFFIX: String = ".fileprovider"
