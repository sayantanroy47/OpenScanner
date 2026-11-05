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

/** The timeline (FR-LIB-011): the library's documents grouped by the month each was scanned. Opened from search. */
@Serializable
data object TimelineRoute : NavKey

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

/**
 * One section of Settings, opened beside the section list on a medium or expanded window (FR-UX-008). On a compact
 * window the sections are one scrolling page and this key is never pushed.
 */
@Serializable
data class SettingsSectionRoute(val sectionId: String) : NavKey

/** What the app knows about itself, as lines a person can read and share (M1 1.25-02, FR-SEC-012). */
@Serializable
data object DiagnosticsRoute : NavKey

/** The saved crash report, to read and then share or delete (M1 1.25-03, FR-SEC-012). */
@Serializable
data object CrashReportRoute : NavKey

/**
 * The first-run screens: the privacy promise, the camera permission, a first scan (M1 1.25-01, FR-UX-012). Shown once.
 */
@Serializable
data object OnboardingRoute : NavKey

/** The debug drawer's screens, present only in debug builds. */
@Serializable
data object DesignGalleryRoute : NavKey

@Serializable
data object LicensesRoute : NavKey

/** The editor for one automation rule, or for a new rule when [ruleId] is null (M6 6.5, FR-WFL-001). */
@Serializable
data class RuleEditRoute(val ruleId: String? = null) : NavKey

/** The rule log: what each rule did to which document and when, with undo and the held matches (M6 6.5, FR-WFL-001). */
@Serializable
data object RuleLogRoute : NavKey

/** The trash (FR-LIB-006). */
@Serializable
data object TrashRoute : NavKey

/** The document screen for one document (FR-EDT-008). */
@Serializable
data class DocumentRoute(val documentId: String) : NavKey

/**
 * One PDF document, read in the viewer (M3 3.1, FR-VWR-001 to FR-VWR-004). A PDF document opens here rather than in the document
 * screen, which has pages to show and a PDF does not.
 */
@Serializable
data class ViewerRoute(
    val documentId: String,
    /** The page (from 0) to open on, for a search hit on a later page of the PDF (A9-D02); null opens where the viewer would. */
    val page: Int? = null,
    /** The words that found the page, for the viewer to mark on it; null when the viewer was not opened from a search. */
    val query: String? = null,
) : NavKey

/**
 * One PDF another app shared with OpenScanner to be read, without importing it (M3 3.2, FR-VWR-008). [uri] is the content or file
 * address the sender granted; the viewer reads it through a descriptor and only copies it into the library when asked.
 */
@Serializable
data class ExternalViewerRoute(val uri: String) : NavKey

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
  * ("Insert from file"). [workId] is an import that is already running - the share target starts one and opens the
  * route to
 * watch it - and the screen goes straight to its progress.
 */
@Serializable
data class ImportRoute(
    val target: String? = null,
    val workId: String? = null,
    /**
     * Content URIs dropped onto a screen (FR-UX-014), as strings. The import starts with them already chosen, exactly as if they had
     * been picked. They carry the drop's read grant, which lasts as long as the activity.
     */
    val dropped: List<String> = emptyList(),
    /**
     * A batch the share target staged and kept because some of it is already in the library (X7-012): the screen opens on the
     * question of what to do with those, as an import chosen here does. The id of the staging folder, never a path.
     */
    val held: String? = null,
) : NavKey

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
  * The passport and ID photo maker for one page of the library (M1 1.20-02, FR-EDT-020): frame the head to a country's
  * rule,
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

/**
 * The share and save sheet for one document, or for several (FR-SND-001, Phase 4).
 *
 * The extra fields all default, so a route saved before they existed reads as it always did: a whole single document.
 */
@Serializable
data class ShareRoute(
    val documentId: String,
    /**
     * Straight to the system's share chooser once the default file is built: the review's Share, the third tap
     * (FR-UX-003).
     */
    val quick: Boolean = false,
    /** The one page a table's Share is for (A8b-012): the share sends that page, not the whole document. Null for the whole document. */
    val pageId: String? = null,
    /**
     * The other documents of a multi-select share, after [documentId], in the order the person selected them (A10a-010). Empty for one
     * document.
     */
    val moreDocumentIds: List<String> = emptyList(),
) : NavKey {
    /** Every document this share is for, the first one first. */
    val documentIds: List<String> get() = listOf(documentId) + moreDocumentIds
}

/** The Sending list: every send to a destination, its progress and its failures (FR-SND-007, phase 2.4). */
@Serializable
data object SendingRoute : NavKey

/**
 * One smart folder, opened from its Home tile (M6 6.4, FR-LIB-010, M2 6.6 FR-UX-013): the search screen with that folder run.
 * The search screen is the folder's home, so the route is a search with the folder already open.
 */
@Serializable
data class SmartFolderRoute(val folderId: String) : NavKey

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
data class WarrantyRoute(val warrantyId: String? = null, val documentId: String? = null) : NavKey

/**
 * What was read from a receipt or an invoice: its values, its checks and the ledger entry it suggests (M2 6.2, FR-AI-008). A null
 * [documentId] asks the person which document to read.
 */
@Serializable
data class ReceiptReadRoute(val documentId: String? = null) : NavKey

/** An e-invoice file the person chose, read and checked (M2 6.2, FR-CNV-015). [path] is the copy the app made of the file. */
@Serializable
data class InvoiceFileRoute(val path: String) : NavKey

/** The IDs & Cards shelf: the cards, with barcodes to show at a till (M2 6.6, FR-LIB-016). */
@Serializable
data object ShelfRoute : NavKey

/**
 * One card: its barcode large, and its sensitive lock (M2 6.6, FR-LIB-016). A sensitive card shows only after the app lock is passed.
 */
@Serializable
data class CardRoute(val documentId: String) : NavKey

/** The people, pets, vehicles and homes that documents are assigned to (M2 6.6, FR-LIB-015). */
@Serializable
data object PeopleRoute : NavKey

/** One person, pet, vehicle or home: its documents and their expiry reminders (M2 6.6, FR-LIB-015). */
@Serializable
data class PersonRoute(val personId: String) : NavKey

/** The application kits (M2 6.6, FR-LIB-017). */
@Serializable
data object KitsRoute : NavKey

/** One kit: its checklist, its documents and the export (M2 6.6, FR-LIB-017). */
@Serializable
data class KitRoute(val kitId: String) : NavKey

/** One document's notes, voice notes and linked documents (M2 6.6, FR-LIB-014). */
@Serializable
data class NotesRoute(val documentId: String) : NavKey

/** The storage manager: what the library takes, and the clean-ups that give space back (M2 6.6, FR-LIB-013). */
@Serializable
data object StorageRoute : NavKey

/**
 * The review inbox: the suggestions waiting for a tap, the history of AI changes with undo, the correspondents, and the custom
 * fields per document type (M6 6.1, FR-AI-002, FR-AI-006, FR-AI-007).
 */
@Serializable
data object InboxRoute : NavKey

/** Reordering, rotating and deleting the pages of one PDF document, saved as an incremental update (FR-PDF-001). */
@Serializable
data class PdfOrganizeRoute(val documentId: String) : NavKey

/**
 * Merging several PDF documents into one, keeping or creating bookmarks (FR-PDF-002). [initialDocumentId] is pre-selected when set;
 * [documentIds] are the documents the library sent, in the order they were chosen (a selection that holds a PDF, DF1-014).
 */
@Serializable
data class PdfMergeRoute(val initialDocumentId: String? = null, val documentIds: List<String> = emptyList()) : NavKey

/** Splitting one PDF document by ranges, every N pages, target size or bookmarks (FR-PDF-003). */
@Serializable
data class PdfSplitRoute(val documentId: String) : NavKey

/** Compressing one PDF document with a size prediction before anything is written (FR-PDF-004). */
@Serializable
data class PdfCompressRoute(val documentId: String) : NavKey

/** Password-protecting one PDF document with AES-256 and permissions (FR-PDF-007). */
@Serializable
data class PdfProtectRoute(val documentId: String) : NavKey

/** Removing the password and restrictions from one PDF document, as an explicit action (FR-PDF-007). */
@Serializable
data class PdfUnlockRoute(val documentId: String) : NavKey

/**
 * The page workbench (phase 5.1, FR-PDF-006 to 017): one grid over several PDFs, with the order, stamp, layout and scan operations.
 * [documentId] opens it with that document already in the grid, and [tab] opens the tab the tool is listed under.
 */
@Serializable
data class PdfWorkbenchRoute(val documentId: String? = null, val tab: String = WORKBENCH_TAB_ORDER) : NavKey

/** The workbench's tabs, by the name a tool route carries: order (FR-PDF-009 to 011), stamps (006, 013, 014), layout (015) and scan (016, 017). */
const val WORKBENCH_TAB_ORDER = "order"
const val WORKBENCH_TAB_STAMPS = "stamps"
const val WORKBENCH_TAB_LAYOUT = "layout"
const val WORKBENCH_TAB_SCAN = "scan"
/** Editing the content of one PDF document: text and pictures added, a line of text or a picture replaced (FR-PDF-012). */
@Serializable
data class PdfContentEditRoute(val documentId: String) : NavKey

/** Expert compression of one PDF document: per-image resolution and quality, and font, object-stream and thumbnail switches (FR-PDF-020). */
@Serializable
data class PdfExpertCompressRoute(val documentId: String) : NavKey
/** Filling and signing one PDF document: its viewer, opened in Fill & Sign mode (M4 4.1, FR-FRM-001 to 005, FR-SIG-005). */
@Serializable
data class PdfFillSignRoute(val documentId: String) : NavKey
/** Making one PDF fillable: its fields, their tab and calculation order, and the form data it exchanges (M4 4.2, FR-FRM-006 to 008). */
@Serializable
data class PdfFormDesignerRoute(val documentId: String) : NavKey

/** The Tools hub: every tool in one searchable place (FR-LIB-009). Opened from the library's Tools action. */
@Serializable
data object ToolsRoute : NavKey

/** Images to PDF: pick pictures, put them in order, choose the page and add the PDF to the library (FR-CNV-001). */
@Serializable
data class ImagesToPdfRoute(val pickedUri: String? = null) : NavKey

/** PDF to pictures: pick a PDF and save its pages as JPG, PNG or WebP, one file per page or in a ZIP (FR-CNV-002). */
@Serializable
data class PdfToImagesRoute(val documentId: String? = null, val pickedUri: String? = null) : NavKey

/** PDF to Office: pick a PDF and save its text and layout as a Word, PowerPoint, HTML, Markdown, JSON or EPUB file (M5 5.3). */
@Serializable
data class PdfToOfficeRoute(val documentId: String? = null, val pickedUri: String? = null) : NavKey

/** Archival images: pick a PDF and save its pages losslessly, one PNG per page or one multi-page TIFF (FR-CNV-013). */
@Serializable
data class ArchivalImagesRoute(val pickedUri: String? = null) : NavKey

/** What a flowed-text or comic conversion reads. Each is a Tools hub entry of its own (FR-CNV-011). */
@Serializable
enum class FlowKind {
    PLAIN_TEXT,
    MARKDOWN,
    HTML,
    EPUB,
    FB2,
    WEB,
    COMIC,
    MOBI,
    XPS,
}

/** Text, book or page to PDF, for the kind it is opened with (FR-CNV-011). The result is queued into the library as a PDF. */
@Serializable
data class FlowToPdfRoute(val kind: FlowKind, val pickedUri: String? = null) : NavKey

/**
 * The dock's stops (Milestone R, N2): Library, Find, the orb (the scan), Tools and Settings, in the order a thumb meets them.
 * The orb is the middle slot and is a destination too, so the shell can highlight it while the camera is open.
 */
enum class DockDestination(val route: NavKey, val labelKey: String) {
    LIBRARY(LibraryRoute, "nav_library"),
    FIND(SearchRoute, "nav_find"),
    SCAN(CameraRoute(), "nav_scan"),
    TOOLS(ToolsRoute, "nav_tools"),
    SETTINGS(SettingsRoute, "nav_settings"),
    ;

    companion object {
        /** The four stops the bar draws, in order; the orb sits between the second and the third. */
        val barStops: List<DockDestination> = listOf(LIBRARY, FIND, TOOLS, SETTINGS)

        fun forRoute(route: NavKey?): DockDestination? = entries.firstOrNull { it.route == route }
    }
}

/**
 * The stop a screen opened from a stop belongs to, so a wide window keeps that stop highlighted: Find's results, the timeline
 * and the cards shelf are Find's; the tool screens are Tools'. Null for every other key.
 */
fun NavKey.dockSubStop(): DockDestination? = when {
    this is TimelineRoute || this is ShelfRoute -> DockDestination.FIND
    isToolRoute() -> DockDestination.TOOLS
    else -> null
}

/**
 * The screens the Tools stop opens (Milestone R, N2 and T2): the document tools, the conversions, the money and records, the
 * automations, the Suggestions inbox and the transfer. Kept beside [DockDestination] so the stop and its sub-screens agree.
 */
fun NavKey.isToolRoute(): Boolean = when {
    this is ImagesToPdfRoute || this is PdfToImagesRoute || this is PdfToOfficeRoute || this is ArchivalImagesRoute -> true
    this is ConvertFileRoute || this is FlowToPdfRoute || this is PdfMergeRoute || this is PdfSplitRoute || this is PdfCompressRoute -> true
    this is PdfProtectRoute || this is PdfUnlockRoute || this is PdfWorkbenchRoute || this is PdfStructureRoute -> true
    this is PdfContentEditRoute || this is PdfExpertCompressRoute || this is PdfFillSignRoute -> true
    this is PdfFormDesignerRoute || this is PdfOrganizeRoute || this is PdfCopyRoute -> true
    this is LedgerRoute || this is ExpenseReportRoute || this is ExpenseRoute || this is WarrantiesRoute || this is WarrantyRoute -> true
    this is ReceiptReadRoute || this is InvoiceFileRoute || this is BarcodeHistoryRoute -> true
    this is RecipesRoute || this is RecipeEditRoute || this is RecipeRunSetupRoute || this is RecipeRunRoute -> true
    this is RuleEditRoute || this is RuleLogRoute || this is InboxRoute -> true
    this is MigrationImportRoute || this is LibraryExportRoute || this is TransferRoute -> true
    this is AllToolsRoute -> true
    this is AutomationsRoute || this is AutomationEditRoute || this is AutomationLogRoute -> true
    this is AutomationOtherAppsRoute || this is AutomationOtherAppsAdvancedRoute -> true
    else -> false
}

/** PDF structure tools for one document: making it searchable, its bookmarks, or its page labels (M3 5.2). [section] names the tab. */
@Serializable
data class PdfStructureRoute(val documentId: String, val section: String) : NavKey

/** One document's version history (FR-LIB-012, phase 5.5): every saved version, with its preview, restore and delete. */
@Serializable
data class DocumentHistoryRoute(val documentId: String) : NavKey

/** The saved PDF recipes (FR-WFL-003, phase 5.5). With [documentIds], the list chooses the recipe to run on those documents. */
@Serializable
data class RecipesRoute(val documentIds: List<String> = emptyList()) : NavKey

/** The recipe editor (phase 5.5): a new recipe when [recipeId] is null, otherwise the saved recipe. */
@Serializable
data class RecipeEditRoute(val recipeId: String? = null) : NavKey

/** The start of a batch run of [recipeId] on [documentIds] (phase 5.5): the password when a step needs one, then the run begins. */
@Serializable
data class RecipeRunSetupRoute(val recipeId: String, val documentIds: List<String>) : NavKey

/** One batch run (phase 5.5): its progress and each document's result, while it runs or after it has finished. */
@Serializable
data class RecipeRunRoute(val runId: String) : NavKey

/** The destination profile editor (M7 7.1, FR-SND-008): a new profile when [profileId] is null, otherwise the saved profile. */
@Serializable
data class ProfileEditorRoute(val profileId: Long? = null) : NavKey

/** Choose the SharePoint library uploads go to (M7 7.1, FR-SND-009). Opened from Settings, Destinations. */
@Serializable
data object SharePointLibraryRoute : NavKey

/** Choose the OneNote section scanned pages go to (M7 7.4, FR-SND-014). Opened from Settings, Destinations. */
@Serializable
data object OneNoteSectionRoute : NavKey

/** Imports another app's scans from a folder or a ZIP (M7 7.3, FR-LIB-018). */
@Serializable
data object MigrationImportRoute : NavKey

/** Writes the whole library in open formats (M7 7.3, FR-LIB-019). */
@Serializable
data object LibraryExportRoute : NavKey

/** Send documents to a computer's browser over Wi-Fi, with a PIN (M7 7.4, FR-SND-016). */
@Serializable
data class TransferRoute(val documentId: String? = null) : NavKey

/** Encrypted library backup (M7 7.3, FR-SND-013): back up now, or with [restore], restore from a backup file. */
@Serializable
data class BackupRoute(val restore: Boolean = false) : NavKey
