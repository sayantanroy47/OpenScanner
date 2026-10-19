// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.time.Instant

/** An expense category (FR-AI-012). */
@JvmInline
@Serializable
value class ExpenseCategoryId(val value: String) {
    override fun toString(): String = value
}

/** One line of the expense ledger (FR-AI-012). */
@JvmInline
@Serializable
value class ExpenseId(val value: String) {
    override fun toString(): String = value
}

/** A tracked product's warranty (FR-AI-013). */
@JvmInline
@Serializable
value class WarrantyId(val value: String) {
    override fun toString(): String = value
}

/**
 * The categories the ledger starts with (FR-AI-012). The keys are stable; the names are shown from resources, so a language
 * change renames them without touching stored data. A category the person adds has no key.
 */
object BuiltInExpenseCategories {
    const val TRAVEL: String = "travel"
    const val MEALS: String = "meals"
    const val OFFICE: String = "office"
    const val UTILITIES: String = "utilities"
    const val HEALTH: String = "health"
    const val OTHER: String = "other"

    val keys: List<String> = listOf(TRAVEL, MEALS, OFFICE, UTILITIES, HEALTH, OTHER)

    /** The stored id of a built-in category: the same for every install, so a re-seed never duplicates it. */
    fun idOf(key: String): ExpenseCategoryId = ExpenseCategoryId("builtin-$key")
}

/** A category of the ledger. [builtInKey] is set for the built-in ones, null for the ones the person made. */
data class ExpenseCategory(
    val id: ExpenseCategoryId,
    val builtInKey: String?,
    val name: String,
)

/**
 * One ledger entry: what was paid, where, when, in which currency, and under which category.
 *
 * The amount is in the currency's minor units (cents for EUR, yen for JPY), so a total is an exact integer sum and never a
 * float. [documentId] is the receipt or invoice the entry came from, when there is one; deleting that document keeps the entry.
 */
data class ExpenseEntry(
    val id: ExpenseId,
    val documentId: DocumentId?,
    val vendor: String,
    val occurredOn: LocalDate,
    val amountMinor: Long,
    val taxMinor: Long?,
    val currency: String,
    val categoryId: ExpenseCategoryId?,
    val note: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * A product's warranty (FR-AI-013). [expiresOn] is derived, not stored: the cover runs for [months] from [purchasedOn] and its
 * last day is the day before the same date that many months later.
 */
data class Warranty(
    val id: WarrantyId,
    val product: String,
    val model: String,
    val serial: String,
    val purchasedOn: LocalDate,
    val months: Int,
    /** The receipt or invoice the purchase is proved by, when one is in the library. */
    val receiptDocumentId: DocumentId?,
    /** A photograph of the product, for a claim. */
    val photoDocumentId: DocumentId?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val expiresOn: LocalDate get() = purchasedOn.plusMonths(months.toLong()).minusDays(1)
}

/** Where a financial read's values came from. The embedded sources are ground truth and override what the text said (FR-AI-009). */
@Serializable
enum class FinancialSource {
    OCR,
    UPI,
    EPC,
    SWISS_QR,
    E_INVOICE,

    /** The signed QR of an Indian GST e-invoice. Its signature is not checked by this build (see [FinancialRead.signatureNotChecked]). */
    GST_QR,
}

/** A rectangle on a page, as fractions of the page: left, top, right and bottom. Stored with a read so a value can be shown on the page. */
@Serializable
data class ReadBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * A text value read from a document, with where it came from and how sure the reader was. [literal] is the text as it was
 * written on the page or in the code; a value is only kept while that text is still there (NFR-AI-001).
 */
@Serializable
data class ReadText(
    val value: String,
    val confidence: Float,
    val pageIndex: Int = 0,
    val box: ReadBox? = null,
    val literal: String = "",
)

/** An amount read from a document, in minor units of the read's currency. */
@Serializable
data class ReadAmount(
    val minor: Long,
    val confidence: Float,
    val pageIndex: Int = 0,
    val box: ReadBox? = null,
    val literal: String = "",
)

/** One line of an invoice or a receipt. [quantityText] keeps the quantity as written (`2`, `1,5 kg`). */
@Serializable
data class ReadLine(
    val description: String,
    val quantityText: String? = null,
    val unitMinor: Long? = null,
    val amountMinor: Long,
    val pageIndex: Int = 0,
    val box: ReadBox? = null,
)

/** One VAT or tax breakdown row of an e-invoice: the rate, the taxable base and the tax on it. */
@Serializable
data class ReadTaxLine(
    val ratePercent: String?,
    val basisMinor: Long,
    val taxMinor: Long,
)

/** The arithmetic and mandatory-field rules a read is checked against (FR-AI-008, FR-CNV-015). */
@Serializable
enum class CheckRule {
    /** The line items add up to the subtotal (or to the total, when there is no subtotal or tax). */
    LINES_SUM,

    /** The subtotal plus the tax is the total. */
    TOTAL_ADDS_UP,

    /** The tax breakdown adds up to the tax total. */
    TAX_BREAKDOWN_SUMS,

    /** A value the profile requires is present. */
    REQUIRED_FIELD,

    /** An identifier has the shape its standard gives it: a GSTIN, an IRN, an IBAN. A shape check, not a validity check. */
    IDENTIFIER_FORMAT,
}

/** One check and whether it passed. A failed check flags the read; nothing is corrected to make it pass. */
@Serializable
data class ReadCheck(
    val rule: CheckRule,
    val passed: Boolean,
    /** A short, language-neutral note, such as the field name a required check was about. */
    val detail: String? = null,
)

/**
 * What was read from one document's financial paper, or from one embedded payment code or e-invoice (FR-AI-008, FR-AI-009).
 *
 * It is stored as JSON beside the document. Every value has its confidence and where it came from; the checks say whether the
 * numbers agree with each other. The model is versioned by its shape: a field added later has a default, so an old row still reads.
 */
@Serializable
data class FinancialRead(
    val source: FinancialSource,
    /** The e-invoice profile (`XRechnung`, `Factur-X`, `ZUGFeRD`, `EN 16931`) or null when none is named. */
    val profile: String? = null,
    val number: ReadText? = null,
    val vendor: ReadText? = null,
    val buyer: ReadText? = null,
    /** An IBAN or a UPI address: where the money is to be paid. */
    val payeeAccount: ReadText? = null,
    /** The seller's tax registration number: a GSTIN for Indian invoices, a VAT number elsewhere. */
    val sellerTaxId: ReadText? = null,
    /** The buyer's tax registration number, when the document names one. */
    val buyerTaxId: ReadText? = null,
    /** The Invoice Reference Number of an Indian GST e-invoice: 64 hexadecimal characters. */
    val irn: ReadText? = null,
    /** ISO `yyyy-MM-dd`. */
    val date: ReadText? = null,
    val dueDate: ReadText? = null,
    /** ISO 4217 code, for example `EUR`. */
    val currency: ReadText? = null,
    val total: ReadAmount? = null,
    val subtotal: ReadAmount? = null,
    val tax: ReadAmount? = null,
    val lines: List<ReadLine> = emptyList(),
    val taxLines: List<ReadTaxLine> = emptyList(),
    val checks: List<ReadCheck> = emptyList(),
    /** Candidates that failed grounding and were dropped (NFR-AI-001). */
    val ungrounded: Int = 0,
    /**
     * True when the read comes from a signed payload this build has not verified (a GST e-invoice's QR). The read still shows its values, and
     * the screen says the signature was not checked. Signature verification against the IRP certificate is not delivered.
     */
    val signatureNotChecked: Boolean = false,
) {
    /** True when a check failed: the read is shown as flagged, and nothing is filed on the strength of it. */
    val flagged: Boolean get() = checks.any { !it.passed }
}
