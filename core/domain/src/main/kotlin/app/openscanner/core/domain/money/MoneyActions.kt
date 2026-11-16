// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Warranty
import app.openscanner.engine.pdf.PdfEmbeddedFiles
import app.openscanner.engine.pdf.PdfReportWriter
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.PlacedText
import app.openscanner.engine.pdf.ReportPage
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The formats a ledger report is written in. */
enum class LedgerFormat(val extension: String) {
    CSV("csv"),
    XLSX("xlsx"),
    PDF("pdf"),
}

/**
 * The words the PDFs are written with. The screens pass their localised strings in, so this module stays free of resources and each PDF reads
 * in the person's language.
 */
data class ReportLabels(
    val reportHeading: String,
    val period: String,
    val entries: String,
    val totals: String,
    val date: String,
    val vendor: String,
    val category: String,
    val amount: String,
    val warrantyHeading: String,
    val product: String,
    val model: String,
    val serial: String,
    val purchased: String,
    val months: String,
    val expires: String,
    val status: String,
    val statusActive: String,
    val statusSoon: String,
    val statusExpired: String,
    val item: String,
    val detail: String,
    val receipt: String,
    val photo: String,
    val linked: String,
    val notLinked: String,
    val generated: String,
    val receipts: String,
    val tax: String,
    val currency: String,
    val note: String,
)

/**
 * The money features' use cases (M2 6.2, FR-AI-008 to FR-AI-013, FR-CNV-015): reading a document's receipt, reading an e-invoice file, writing a
 * ledger report (with its receipts appendix) and a claim pack. Each one takes its inputs from the repositories and the engine, and writes through
 * [FileStore] and [PdfReportWriter]; no file or Android type is named here.
 */
class MoneyActions(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val reads: FinancialReadRepository,
    private val exports: ExportDocument,
    private val pdfWriter: PdfReportWriter,
    private val embeddedFiles: PdfEmbeddedFiles,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    private val locale: () -> Locale = { Locale.getDefault() },
    private val today: () -> LocalDate = { LocalDate.now() },
) : MoneyUseCases {
    /**
     * Reads a document's receipt from the text its pages carry, and from the payment code in its barcode when one was read. The embedded code is
     * ground truth, so its values replace the text's guesses. The read is kept for the document and returned.
     */
    override suspend fun readDocument(documentId: DocumentId): FinancialRead? = withContext(dispatchers.io) {
        val document = documents.document(documentId) ?: return@withContext null
        val pages = documents.pages(documentId).mapNotNull { page ->
            ocr.readRecorded(page)?.let { ExtractionPage(page.id.value, page.index, it) }
        }
        val fromText = ReceiptReader.read(pages, locale(), today())
        val embedded = document.barcode?.let { PaymentCodes.read(it) }
        val read = if (embedded != null) FinancialOverlay.merge(fromText, embedded) else fromText
        // A failed save leaves the read on screen all the same; it is simply read again the next time the document is opened.
        reads.save(documentId, read)
        read
    }

    override suspend fun readingOf(documentId: DocumentId): FinancialRead? = reads.read(documentId)

    /**
     * Reads an e-invoice from a file the person chose: an XML file, or a PDF that carries one (ZUGFeRD, Factur-X, XRechnung). Nothing is saved; the
     * read is shown, and the person decides whether it becomes a ledger entry. Null when the file holds no e-invoice.
     */
    override suspend fun readInvoiceFile(path: String): FinancialRead? = withContext(dispatchers.io) {
        if (path.endsWith(".pdf", ignoreCase = true)) {
            // Only XML files that do not declare themselves too large are copied out of the PDF; a large attachment the reader
            // would refuse is never read into memory. EInvoiceReader still checks the size of the bytes it gets.
            val invoices = embeddedFiles.read(path) { name, declared ->
                name.endsWith(".xml", ignoreCase = true) && (declared == null || declared <= EInvoiceReader.MAX_BYTES)
            }
            EInvoiceReader.fromAttachments(invoices)
        } else {
            fileStore.readBytesAt(path, EInvoiceReader.MAX_BYTES.toLong())?.let { EInvoiceReader.read(it) }
        }
    }

    override suspend fun stageInvoice(source: InputStream, extension: String, now: Long): OsResult<String> =
        withContext(dispatchers.io) {
            val safe = extension.lowercase().filter { it.isLetterOrDigit() }.take(MAX_EXTENSION).ifEmpty { "xml" }
            fileStore.writeSharedStream("invoice-$now.$safe", source)
        }

    /**
     * Writes [report] as a file in the share folder and returns its path. [categoryName] names each category; [uncategorised] names the entries that
     * have none. [title] is the PDF's document title. With [includeReceipts], a PDF gets an appendix: one page per receipt that has a document, its
     * first page as a picture; a receipt that cannot be exported is left out rather than failing the report.
     */
    override suspend fun writeReport(
        report: ExpenseReport,
        format: LedgerFormat,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        title: String,
        labels: ReportLabels,
        includeReceipts: Boolean,
    ): OsResult<String> = withContext(dispatchers.io) {
        val name = "expenses-${report.range.from}-${report.range.to}.${format.extension}"
        when (format) {
            LedgerFormat.CSV -> {
                fileStore.writeShared(name, LedgerExport.csv(report, categoryName))
            }

            LedgerFormat.XLSX -> {
                fileStore.writeShared(name, LedgerExport.xlsx(report, categoryName, labels))
            }

            LedgerFormat.PDF -> {
                val appendix = if (includeReceipts) receiptPages(report, labels) else emptyList()
                val pages = ReportPages.ledger(report, categoryName, uncategorised, labels, locale()) + appendix
                val path = fileStore.sharedPath(name)
                when (val written = pdfWriter.write(path, title, pages)) {
                    is PdfWriteResult.Written -> OsResult.success(path)
                    is PdfWriteResult.Failed -> OsResult.failure(OsError.Failed(written.reasonKey, written.cause))
                }
            }
        }
    }

    /** The receipts of [report]: a heading page, then one picture page per receipt that could be exported. Empty when there is none. */
    private suspend fun receiptPages(report: ExpenseReport, labels: ReportLabels): List<ReportPage> {
        val pictures = report.entries.mapNotNull { it.documentId }.distinct().mapNotNull { pictureOf(it) }
        if (pictures.isEmpty()) return emptyList()
        val heading = ReportPage(
            texts = listOf(
                PlacedText(
                    labels.receipts,
                    ReportLayout.MARGIN,
                    ReportLayout.MARGIN + ReportLayout.TITLE_SIZE,
                    ReportLayout.TITLE_SIZE,
                    bold = true,
                ),
            ),
        )
        return listOf(heading) + pictures.map { ReportPage(picture = it) }
    }

    /** The first page of a document as a JPEG, exported through the library's own exporter, or null when that fails. */
    private suspend fun pictureOf(documentId: DocumentId): ByteArray? {
        val document = documents.document(documentId) ?: return null
        val artifact = exports.export(
            document,
            ExportSpec(format = ExportFormat.JPG, pageRange = PageRange.Single(0)),
        ).getOrNull() ?: return null
        return fileStore.readBytesAt(artifact.path, MAX_PICTURE_BYTES)
    }

    /**
     * The claim pack of [warranty] (FR-AI-013): a claim sheet, and the receipt and product photograph the warranty links, as a ZIP in the share
     * folder. A linked document that is gone, or will not export, is left out of the pack rather than failing it.
     */
    override suspend fun claimPack(warranty: Warranty, labels: ReportLabels): OsResult<String> = withContext(dispatchers.io) {
        val receipt = warranty.receiptDocumentId?.let { attachmentOf(it) }
        val photo = warranty.photoDocumentId?.let { attachmentOf(it) }
        val sheetName = "claim-${warranty.id.value}-sheet.pdf"
        val sheetPath = fileStore.sharedPath(sheetName)
        val written = pdfWriter.write(
            sheetPath,
            warranty.product,
            ReportPages.claimSheet(warranty, today(), receipt != null, photo != null, labels, locale()),
        )
        if (written is PdfWriteResult.Failed) return@withContext OsResult.failure(OsError.Failed(written.reasonKey, written.cause))
        val sheet = fileStore.readBytesAt(sheetPath, MAX_PART_BYTES)
            ?: return@withContext OsResult.failure(OsError.Failed("error_claim_sheet_unreadable"))
        val entries = ArrayList<ClaimPack.Entry>()
        entries += ClaimPack.Entry(ClaimPack.Names.SHEET, sheet)
        receipt?.let { entries += ClaimPack.Entry(ClaimPack.Names.RECEIPT, it) }
        photo?.let { entries += ClaimPack.Entry(ClaimPack.Names.PHOTO, it) }
        fileStore.writeShared("claim-${warranty.id.value}.zip", ClaimPack.zip(entries))
    }

    /** A document exported as a PDF, read back as bytes, or null when the document is gone or will not export. */
    private suspend fun attachmentOf(documentId: DocumentId): ByteArray? {
        val document = documents.document(documentId) ?: return null
        val artifact = exports.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return null
        return fileStore.readBytesAt(artifact.path, MAX_PART_BYTES)
    }

    private companion object {
        const val MAX_EXTENSION: Int = 5
        const val MAX_PICTURE_BYTES: Long = 20L * 1024 * 1024
        const val MAX_PART_BYTES: Long = 64L * 1024 * 1024
    }
}

/** The pages of the text PDFs this module writes, laid out by [ReportLayout] from plain values. */
internal object ReportPages {
    /** A date as the person's locale writes it in a medium form, such as `14 Oct 2026` in English (A12b-D02). The files keep ISO dates. */
    fun dateText(date: LocalDate, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)

    fun ledger(
        report: ExpenseReport,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        labels: ReportLabels,
        locale: Locale,
    ): List<ReportPage> {
        val rows = report.entries.map { entry ->
            listOf(
                dateText(entry.occurredOn, locale),
                entry.vendor,
                entry.categoryId?.let { categoryName(it) }?.takeIf { it.isNotEmpty() } ?: uncategorised,
                entry.currency + " " + MoneyFormat.plain(entry.amountMinor, entry.currency),
            )
        }
        val footer = report.totalsByCurrency.map { (currency, total) ->
            listOf("", labels.totals, "", currency + " " + MoneyFormat.plain(total, currency))
        }
        val range = dateText(report.range.from, locale) + " - " + dateText(report.range.to, locale)
        val summary = buildList {
            add(labels.period to range)
            add(labels.entries to report.count.toString())
            report.byCategory.forEach { category ->
                category.totalsByCurrency.forEach { (currency, total) ->
                    add("${category.name} ($currency)" to MoneyFormat.plain(total, currency))
                }
            }
        }
        return ReportLayout.paginate(
            title = labels.reportHeading,
            subtitle = labels.period + ": " + range,
            summary = summary,
            columns = listOf(
                ReportColumn(labels.date, 2f),
                ReportColumn(labels.vendor, 3f),
                ReportColumn(labels.category, 2f),
                ReportColumn(labels.amount, 2f, alignRight = true),
            ),
            rows = rows,
            footer = footer,
        )
    }

    fun claimSheet(
        warranty: Warranty,
        today: LocalDate,
        hasReceipt: Boolean,
        hasPhoto: Boolean,
        labels: ReportLabels,
        locale: Locale,
    ): List<ReportPage> {
        val status = when (WarrantyStatuses.of(warranty, today)) {
            WarrantyStatus.ACTIVE -> labels.statusActive
            WarrantyStatus.EXPIRING_SOON -> labels.statusSoon
            WarrantyStatus.EXPIRED -> labels.statusExpired
        }
        val linked = labels.linked
        val missing = labels.notLinked
        return ReportLayout.paginate(
            title = warranty.product,
            subtitle = labels.warrantyHeading,
            summary = listOf(
                labels.model to warranty.model.ifEmpty { "-" },
                labels.serial to warranty.serial.ifEmpty { "-" },
                labels.purchased to dateText(warranty.purchasedOn, locale),
                labels.months to warranty.months.toString(),
                labels.expires to dateText(warranty.expiresOn, locale),
                labels.status to status,
            ),
            columns = listOf(
                ReportColumn(labels.item, 2f),
                ReportColumn(labels.detail, 3f),
            ),
            rows = listOf(
                listOf(labels.receipt, if (hasReceipt) linked else missing),
                listOf(labels.photo, if (hasPhoto) linked else missing),
                listOf(labels.generated, dateText(today, locale)),
            ),
        )
    }
}
