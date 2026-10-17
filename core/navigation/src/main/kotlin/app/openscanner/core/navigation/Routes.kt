// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * The app's navigation keys.
 *
 * The plan puts nav keys in each feature's `api` module so `core:model` never changes when a screen
 * is added. The four top-level destinations are the exception: they are the shell's own routes
 * (the dock switches between them) and every screen navigates to them, so they live here as data
 * and no feature-API module exists just to hold one `data object`.
 *
 * Feature-owned, argument-carrying routes (a specific document, the review screen for a page)
 * live in their feature's `api` module as the plan describes.
 */
@Serializable
data object LibraryRoute : NavKey

/** The search field lives at the top of the library; this key is v1.0's search entry. */
@Serializable
data object SearchRoute : NavKey

/**
 * The viewfinder (FR-CAP-009, FR-CAP-010).
 *
 * @param documentId when set, the camera reopens that document instead of starting a new one: a draft the user
 *   left mid-scan, or a finished document they are adding pages to.
 * @param modeId the capture mode to open in, or null for the default.
 * @param retakePageId when set, the next capture replaces this page in place rather than adding one.
 */
@Serializable
data class CameraRoute(
    val documentId: String? = null,
    val modeId: String? = null,
    val retakePageId: String? = null,
    /** True when another app asked for the scan: it gets one file back, so a stack is never cut into several (1.16). */
    val oneDocument: Boolean = false,
) : NavKey

@Serializable
data object SettingsRoute : NavKey

/** What the app knows about itself, as lines a person can read and share (M1 1.25-02, FR-SEC-012). */
@Serializable
data object DiagnosticsRoute : NavKey

/** The saved crash report, to read and then share or delete (M1 1.25-03, FR-SEC-012). */
@Serializable
data object CrashReportRoute : NavKey

/** The first-run screens: the privacy promise, the camera permission, a first scan (M1 1.25-01, FR-UX-012). Shown once. */
@Serializable
data object OnboardingRoute : NavKey

/** The debug drawer's screens, present only in debug builds. */
@Serializable
data object DesignGalleryRoute : NavKey

@Serializable
data object LicensesRoute : NavKey

/** The trash (FR-LIB-006). */
@Serializable
data object TrashRoute : NavKey

/** The document screen for one document (FR-EDT-008). */
@Serializable
data class DocumentRoute(val documentId: String) : NavKey

/** The review screen for one page of one document (FR-EDT-001, Phase 5). */
@Serializable
data class EditorRoute(val documentId: String, val pageId: String) : NavKey

/**
 * One document's pages with the text on them: select, copy and correct (FR-OCR-005, FR-OCR-006).
 *
 * [query] is what a search was for, when the page was reached from a result (M1 1.10-06); the page marks the words that
 * matched it. Empty when the person opened the page themselves.
 */
@Serializable
data class PageViewerRoute(val documentId: String, val pageId: String, val query: String = "") : NavKey

/**
 * Bringing files in as scan pages (M1 1.12, FR-LIB-001, FR-EDT-008).
 *
 * With neither argument it is the chooser: photographs or files. [target] is a document the pages are appended to
 * ("Insert from file"). [workId] is an import that is already running - the share target starts one and opens the route to
 * watch it - and the screen goes straight to its progress.
 */
@Serializable
data class ImportRoute(val target: String? = null, val workId: String? = null) : NavKey

/**
 * What is about to go back to the app that asked for a scan, with its size and "Fit under X" (M1 1.13-05).
 *
 * Only the scan-for-result activity navigates here, once the review is finished.
 */
@Serializable
data class ReturnRoute(val documentId: String) : NavKey

/** What the barcode mode has read, newest first, with clear (M1 1.7-09). */
@Serializable
data object BarcodeHistoryRoute : NavKey

/**
 * The passport and ID photo maker for one page of the library (M1 1.20-02, FR-EDT-020): frame the head to a country's rule,
 * choose the background and the print sheet, and save or share the result.
 */
@Serializable
data class IdPhotoRoute(val documentId: String, val pageId: String) : NavKey

/** One page's table as cells to read and correct (M1 1.22-02, FR-OCR-007). */
@Serializable
data class TableRoute(val documentId: String, val pageId: String) : NavKey

/** Checking a document's evidence record, or an evidence export, against its pages (M1 1.23-04, FR-SEC-005). */
@Serializable
data class VerifyRoute(val documentId: String) : NavKey

/** The share and save sheet for one document (FR-SND-001, Phase 4). */
@Serializable
data class ShareRoute(
    val documentId: String,
    /** Straight to the system's share chooser once the default file is built: the review's Share, the third tap (FR-UX-003). */
    val quick: Boolean = false,
) : NavKey

/** The search results screen (FR-LIB-007, Phase 10). */
@Serializable
data class SearchResultsRoute(val query: String) : NavKey

/** The expense ledger: what was paid, where, when, in which currency and under which category (M2 6.2, FR-AI-012). */
@Serializable
data object LedgerRoute : NavKey

/** The expense report: a date range and categories, with totals, and CSV, XLSX or PDF export (M2 6.2, FR-AI-012). */
@Serializable
data object ExpenseReportRoute : NavKey

/** One ledger entry to add or change. [documentId] prefills a new entry from that document's read (M2 6.2, FR-AI-012). */
@Serializable
data class ExpenseRoute(val entryId: String? = null, val documentId: String? = null) : NavKey

/** The warranty tracker's list of products (M2 6.2, FR-AI-013). */
@Serializable
data object WarrantiesRoute : NavKey

/** One warranty to add or change, with its expiry, its reminder and its claim pack (M2 6.2, FR-AI-013). */
@Serializable
data class WarrantyRoute(val warrantyId: String? = null) : NavKey

/**
 * What was read from a receipt or an invoice: its values, its checks and the ledger entry it suggests (M2 6.2, FR-AI-008). A null
 * [documentId] asks the person which document to read.
 */
@Serializable
data class ReceiptReadRoute(val documentId: String? = null) : NavKey

/** An e-invoice file the person chose, read and checked (M2 6.2, FR-CNV-015). [path] is the copy the app made of the file. */
@Serializable
data class InvoiceFileRoute(val path: String) : NavKey

/** The dock''s three slots, in order. */
enum class DockDestination(val route: NavKey, val labelKey: String) {
    LIBRARY(LibraryRoute, "nav_library"),
    SCAN(CameraRoute(), "nav_scan"),
    SETTINGS(SettingsRoute, "nav_settings"),
    ;

    companion object {
        fun forRoute(route: NavKey?): DockDestination? = entries.firstOrNull { it.route == route }
    }
}
