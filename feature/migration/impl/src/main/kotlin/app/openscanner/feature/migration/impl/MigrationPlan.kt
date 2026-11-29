// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import app.openscanner.core.domain.importing.ImportFormat
import app.openscanner.core.model.findAllIn
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

/** What one library document an item becomes: a PDF document, or one scanned document made of pictures (D8). */
@Serializable
enum class ItemKind {
    PDF,
    PICTURES,
}

/** Where an item is in the import. [RUNNING] is what a killed worker leaves behind, and what a resume looks at first. */
@Serializable
enum class ItemState {
    PENDING,
    RUNNING,
    DONE,
}

/** Why a file was left out of the import. */
@Serializable
enum class SkipReason {
    /** Not a PDF, JPEG, PNG or WebP: the formats these exporters write. */
    UNSUPPORTED_FORMAT,

    /** A ZIP entry whose name would land outside the folder it was extracted to. */
    UNSAFE_PATH,

    /** A file the phone could not read, or one the document engine could not open. */
    UNREADABLE,

    /** A file in a folder nested deeper than the walk goes. It is named as left out, not dropped without a trace. */
    TOO_DEEP,
}

/**
 * One file of an item, as the importer copies it: [locator] is the document URI the file came from, or the path of the file
 * extracted from a ZIP.
 */
@Serializable
data class PlannedFile(
    val name: String,
    val locator: String,
    val sizeBytes: Long,
    /** What names the source file across imports ([ImportedSources]); null for a plan made before it was kept. */
    val fingerprint: String? = null,
)

/**
 * One library document the import will make (D8).
 *
 * @param app the exporter's name for the scan, as [ScanApp.name]. [ScanApp.UNKNOWN] when no exporter was recognised.
 * @param createdAtMillis the date the scan was made: the date in its name, or the file's own time.
 * @param files the files, in page order for pictures. A PDF item has exactly one.
 * @param state, [documentIds], [filesDone], [pageCountAfterBatch] and [failed] are the progress the importer keeps in the
 *   manifest, so a killed worker continues without duplicates (see [MigrationImporter]).
 */
@Serializable
data class MigrationItem(
    val id: String,
    val kind: ItemKind,
    val title: String,
    val app: String,
    val createdAtMillis: Long,
    val files: List<PlannedFile>,
    val state: ItemState = ItemState.PENDING,
    val documentIds: List<String> = emptyList(),
    val filesDone: Int = 0,
    val pageCountAfterBatch: Int = -1,
    val failed: List<String> = emptyList(),
    /**
     * The title the document carries while it is imported: unique to this item, so a resumed worker can only find its own
     * document, never one the person made meanwhile. The real [title] is put back when the item finishes (A11b-022). Null for
     * an item made before this was kept.
     */
    val workingTitle: String? = null,
)

/** A file the import left out, by its name and where it was found. */
@Serializable
data class SkippedFile(
    val name: String,
    val folder: String,
    val reason: SkipReason,
)

/** What a scan found: the items to import and the files left out. [app] is the exporter most of the items came from. */
@Serializable
data class MigrationPlan(
    val app: String,
    val items: List<MigrationItem>,
    val skipped: List<SkippedFile>,
)

/** A file the scanner found, before it is grouped. [folder] is the path under the chosen folder or ZIP, "" at the top. */
data class ScannedFile(
    val folder: String,
    val name: String,
    val locator: String,
    val sizeBytes: Long,
    val modifiedMillis: Long,
    val format: ImportFormat,
    /** The file's [ImportedSources] fingerprint, so a second import of the same source leaves it out (R12b-013). */
    val fingerprint: String? = null,
)

/** The counts a summary screen shows (FR-LIB-018). */
data class MigrationSummary(
    val app: ScanApp,
    val pdfDocuments: Int,
    val scannedDocuments: Int,
    val pictures: Int,
    val bytes: Long,
    val skipped: Int,
    /** Every app a name was recognised from, in the order first seen; several when no one app leads ([app] is then unknown). */
    val apps: List<ScanApp> = emptyList(),
    /** Files of this source an earlier import already brought in, left out of the counts above (R12b-013). */
    val alreadyImported: Int = 0,
)

/**
 * The words the planner needs that are the app's own, so the planner itself has no Android dependency and its tests can
 * supply plain ones. The app implements it from its string resources.
 */
interface MigrationLabels {
    /** A title for a scan whose name carries no words of its own: "<App> scan <date>". [date] is `yyyy-MM-dd`. */
    fun fallbackTitle(app: ScanApp, date: String): String

    /** A title for a file whose name is nothing but an app's prefix and date, and that is not from a known app. */
    fun plainTitle(): String
}

/**
 * Turns the files a scan found into the items an import makes (FR-LIB-018, D8).
 *
 * - Each PDF is one PDF document.
 * - The JPEG, PNG and WebP pictures of one folder are one scanned document, in the order of their names, so `Scan_2.jpg` comes
 *   before `Scan_10.jpg`. A folder's name is the scan's name. Pictures at the top of a ZIP or a folder are one scanned document
 *   only when their names share a dated stamp (see [scanStamp]); each other one is a document of its own.
 * - Everything else is skipped and listed.
 *
 * A name is read by [ScanNameParser]. The date is the one the name records, else the earliest file's own time. The items are
 * ordered by date, so the library's list is the scans in the order they were made.
 */
object MigrationPlanner {
    private val pictureFormats = setOf(ImportFormat.JPEG, ImportFormat.PNG, ImportFormat.WEBP)

    fun plan(
        files: List<ScannedFile>,
        zone: ZoneId,
        labels: MigrationLabels,
    ): MigrationPlan {
        val skipped = ArrayList<SkippedFile>()
        val drafts = ArrayList<MigrationItem>()
        val pictures = LinkedHashMap<String, MutableList<ScannedFile>>()

        for (file in files.sortedWith(compareBy<ScannedFile>({ it.folder }, { it.name }))) {
            when {
                file.format == ImportFormat.PDF -> drafts += pdfItem(file, zone, labels)
                file.format in pictureFormats -> pictures.getOrPut(file.folder) { ArrayList() }.add(file)
                else -> skipped += SkippedFile(file.name, file.folder, SkipReason.UNSUPPORTED_FORMAT)
            }
        }
        for ((folder, group) in pictures) {
            val ordered = group.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            // Pictures in a folder are one scan. Pictures at the top of a folder or ZIP are one scan only when their names share a
            // dated stamp (a scanner app's page counter); any other picture is a document of its own, so a dump of a camera roll
            // does not become one long scan (A11b-026).
            val scans = if (folder.isEmpty()) {
                ordered.groupBy { scanStamp(it.name, zone)?.let { stamp -> "stamp:$stamp" } ?: "file:${it.locator}" }.values
            } else {
                listOf(ordered)
            }
            for (scan in scans) drafts += pictureItem(folder, scan, zone, labels)
        }

        val ordered = drafts
            .sortedWith(compareBy<MigrationItem>({ it.createdAtMillis }, { it.title }))
            .mapIndexed { index, item -> item.copy(id = "item-" + (index + 1).toString().padStart(4, '0')) }
        val app = dominantApp(ordered)
        return MigrationPlan(app = app.name, items = ordered, skipped = skipped)
    }

    private fun pdfItem(file: ScannedFile, zone: ZoneId, labels: MigrationLabels): MigrationItem {
        val parsed = ScanNameParser.parse(file.name, zone)
        val date = parsed.datedAtMillis ?: file.modifiedMillis
        return MigrationItem(
            id = "",
            kind = ItemKind.PDF,
            title = titleOf(parsed, date, zone, labels),
            app = parsed.app.name,
            createdAtMillis = date,
            files = listOf(PlannedFile(file.name, file.locator, file.sizeBytes, file.fingerprint)),
        )
    }

    private fun pictureItem(
        folder: String,
        group: List<ScannedFile>,
        zone: ZoneId,
        labels: MigrationLabels,
    ): MigrationItem {
        // A folder is named after the scan it holds. Pictures at the top are named after their own name, or after the first page of
        // the stamped scan they belong to.
        val name = if (folder.isNotEmpty()) folder.substringAfterLast('/') else group.first().name
        val parsed = ScanNameParser.parse(name, zone)
        val date = parsed.datedAtMillis ?: group.minOf { it.modifiedMillis }
        return MigrationItem(
            id = "",
            kind = ItemKind.PICTURES,
            title = titleOf(parsed, date, zone, labels),
            app = parsed.app.name,
            createdAtMillis = date,
            files = group.map { PlannedFile(it.name, it.locator, it.sizeBytes, it.fingerprint) },
        )
    }

    /** The title a name gives, or the fallback when the name is only an app's prefix and date. */
    private fun titleOf(parsed: ScanName, dateMillis: Long, zone: ZoneId, labels: MigrationLabels): String = when {
        parsed.remainder.isNotBlank() -> parsed.remainder
        parsed.app == ScanApp.UNKNOWN -> labels.plainTitle()
        else -> labels.fallbackTitle(parsed.app, Instant.ofEpochMilli(dateMillis).atZone(zone).toLocalDate().toString())
    }

    /**
     * The stamp a scanner app gives the pages of one dated scan: the name without its extension and without its page counter, so
     * `Scan 2026-10-01 10.30 (2).jpg` and `Scan 2026-10-01 10.30 (3).jpg` both give `scan 2026-10-01 10.30`. Null when the name has
     * no date, because a name without one (a camera's `IMG_0001`) is never taken as a page of a scan.
     */
    internal fun scanStamp(name: String, zone: ZoneId): String? {
        val date = ScanNameParser.parse(name, zone).datedAtMillis ?: return null
        val stem = name.substringBeforeLast('.', name)
        // The counter goes only when what is left still records the same date: "Scan 2025-10-12" ends in a day, which the counter
        // pattern would take for one, and every day of a month would then share one stamp.
        val withoutCounter = stem.replace(pageCounter, "")
        val kept = if (ScanNameParser.parse(withoutCounter, zone).datedAtMillis == date) withoutCounter else stem
        return kept.trim().lowercase().takeIf { it.isNotEmpty() }
    }

    /** A page counter at the end of a stem: ` (2)`, or a separator and a number such as `_001`. A dot does not count, so a time is kept. */
    private val pageCounter = Regex("""(\s*\(\d{1,3}\)|[\s_-]+\d{1,3})$""")

    /**
     * The exporter most items came from, or [ScanApp.UNKNOWN] when none was recognised or no app leads: a folder with one scan
     * each from three apps is not one app's export, and naming it after whichever came first would file the others wrongly.
     */
    private fun dominantApp(items: List<MigrationItem>): ScanApp {
        val counts = items.filter { it.app != ScanApp.UNKNOWN.name }.groupingBy { it.app }.eachCount()
        val ranked = counts.entries.sortedByDescending { it.value }
        val best = ranked.firstOrNull() ?: return ScanApp.UNKNOWN
        if (ranked.size > 1 && ranked[1].value == best.value) return ScanApp.UNKNOWN
        return ScanApp.valueOf(best.key)
    }
}

/** The summary of a plan, as the summary screen shows it. [alreadyImported] is what [withoutImported] left out. */
fun MigrationPlan.summary(alreadyImported: Int = 0): MigrationSummary = MigrationSummary(
    app = ScanApp.valueOf(app),
    pdfDocuments = items.count { it.kind == ItemKind.PDF },
    scannedDocuments = items.count { it.kind == ItemKind.PICTURES },
    pictures = items.filter { it.kind == ItemKind.PICTURES }.sumOf { it.files.size },
    bytes = items.sumOf { item -> item.files.sumOf { it.sizeBytes } },
    skipped = skipped.size,
    apps = items.map { it.app }.filter { it != ScanApp.UNKNOWN.name }.distinct().map { ScanApp.valueOf(it) },
    alreadyImported = alreadyImported,
)

/**
 * Orders names the way a person reads them: digits compare by value, so `IMG_2` comes before `IMG_10`, and letters compare
 * without regard to case.
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val left = chunks(a)
        val right = chunks(b)
        for (index in 0 until minOf(left.size, right.size)) {
            val x = left[index]
            val y = right[index]
            // ASCII digits only: a name that starts with an Arabic-Indic or other digit is text, not a number to compare by value.
            val result = if (x.first() in '0'..'9' &&
                y.first() in '0'..'9'
            )
                compareNumbers(x, y)
            else
                x.lowercase().compareTo(y.lowercase())
            if (result != 0) return result
        }
        return left.size.compareTo(right.size)
    }

    private fun chunks(text: String): List<String> = Regex("""\d+|\D+""").findAllIn(text).map { it.value }.toList()

    /** By value first, then by length, so `02` and `2` are different names that sort as the same number. */
    private fun compareNumbers(x: String, y: String): Int {
        val xv = x.trimStart('0')
        val yv = y.trimStart('0')
        if (xv.length != yv.length) return xv.length.compareTo(yv.length)
        val byValue = xv.compareTo(yv)
        return if (byValue != 0) byValue else x.length.compareTo(y.length)
    }
}
