// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Recipe

/**
 * What an export produces (ARD 13.1).
 *
 * One value describes a whole export, so share, save and print all reuse the same artifacts and the
 * cache key is the spec's own hash. That is what makes "the size the user sees is the size they get"
 * possible in Phase 11: the bytes are already built when the sheet shows the estimate.
 */
data class ExportSpec(
    val format: ExportFormat,
    val pageRange: PageRange = PageRange.All,
    /** 0-100; ignored by formats that do not re-encode. */
    val quality: Int = DEFAULT_QUALITY,
    val pageSize: PaperPreset = PaperPreset.AUTO,
    /** Null means "use the document's title". */
    val filename: String? = null,
    /** The "Fit under X" cap, in bytes. Phase 11's optimizer reads it (FR-PDF-005). */
    val maxBytes: Long? = null,
    /** True when a searchable PDF should carry the OCR text layer (FR-OCR-004). */
    val includeTextLayer: Boolean = true,
    /**
     * The longest edge a page is rendered to, in pixels.
     *
     * One of the three axes the size optimizer owns (FR-PDF-005). It is on the spec rather than on the
     * renderer because "fit under 5 MB" has to be able to lower it, and a setting the optimizer cannot
     * reach is a setting it cannot use.
     */
    val maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE,
    /**
     * True to encode pages as one bit per pixel.
     *
     * The optimizer's last resort: it is what makes a large text document fit under a small cap, and it
     * is unusable for a photograph. Off by default for exactly that reason.
     */
    val oneBit: Boolean = false,
    /**
     * The parts of pages to black out, for a share-safe copy (FR-SND-018). Empty for every ordinary export.
     *
     * A masked export is a different file from the unmasked one, so the masks are part of the cache key.
     */
    val masks: List<PageMask> = emptyList(),
) {
    /**
     * The cache key (ARD 13.1).
     *
     * Hand-rolled rather than `hashCode()`, so it stays stable across releases and processes: an
     * export cache whose keys move would re-encode files for no reason.
     */
    fun cacheKey(content: String = ""): String {
        val builder = StringBuilder(96)
        builder.append(format.id).append('|')
        builder.append(pageRange.key()).append('|')
        builder.append(quality).append('|')
        builder.append(pageSize.id).append('|')
        builder.append(filename ?: "").append('|')
        builder.append(maxBytes ?: 0).append('|')
        builder.append(if (includeTextLayer) 1 else 0)
        builder.append('|')
        builder.append(maxLongEdgePx)
        builder.append('|')
        builder.append(if (oneBit) 1 else 0)
        // Only a masked export carries this part, so the keys of every other export are the ones they were before masks existed.
        if (masks.isNotEmpty()) {
            builder.append("|masks=")
            masks.sortedBy { it.pageIndex }.forEach { mask ->
                builder.append(mask.pageIndex).append(':')
                mask.regions.forEach { region ->
                    listOf(region.left, region.top, region.right, region.bottom).forEach { value ->
                        builder.append((value * FRACTION_SCALE).toInt()).append(' ')
                    }
                    builder.append(',')
                }
                builder.append(';')
            }
        }
        // What the pages are right now: an edit changes this, and with it the key, so a stale export is never reused.
        builder.append('|').append(content)
        return builder.toString().sha256Hex()
    }

    companion object {
        /** Mask regions are keyed to a ten-thousandth of the page, which is finer than any pixel a render has. */
        private const val FRACTION_SCALE = 10_000f

        const val DEFAULT_QUALITY = 90

        /** About 200 DPI on A4: a legible scan that is not a 40 MP file. */
        const val DEFAULT_MAX_LONG_EDGE = 2480
    }
}

/** The formats the app can export (FR-SND-001). */
enum class ExportFormat(val id: String, val extension: String, val mimeType: String) {
    PDF("pdf", "pdf", "application/pdf"),
    JPG("jpg", "jpg", "image/jpeg"),
    ZIP("zip", "zip", "application/zip"),
    /** One tall image: PDF to long image, FR-CNV-003. */
    LONG_IMAGE("long_image", "jpg", "image/jpeg"),
    /** Reading-order text, FR-CNV-004; the exporter arrives in Phase 9 with OCR. */
    TXT("txt", "txt", "text/plain"),

    /** A workbook with a sheet for each table (M1 1.22-03). */
    XLSX("xlsx", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),

    /** Comma-separated values, RFC 4180 (M1 1.22-03). */
    CSV("csv", "csv", "text/csv"),

    /** The original pages and their signed record, for anyone to check (M1 1.23-03). */
    EVIDENCE("evidence", "zip", "application/zip"),

    /** A Word document that keeps the layout: headings, lists, tables and pictures (M5 5.3, FR-CNV-006). */
    DOCX("docx", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),

    /** A deck with one slide per page, each block where it was on the page (M5 5.3, FR-CNV-008). */
    PPTX("pptx", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),

    /** A web page of the structure, with its pictures inside it (M5 5.3, FR-CNV-009). */
    HTML("html", "html", "text/html"),

    /** A Markdown note with YAML frontmatter for Obsidian, zipped with its pictures (M5 5.3, FR-CNV-009). */
    MARKDOWN("markdown", "zip", "application/zip"),

    /** The structured text of the pages as JSON, for a program to read (M5 5.3, FR-CNV-009). */
    JSON("json", "json", "application/json"),

    /** A reflowable EPUB 3 book with a table of contents from the headings (M5 5.3, FR-CNV-010). */
    EPUB("epub", "epub", "application/epub+zip"),
    ;

    val isArchive: Boolean get() = this == ZIP || this == MARKDOWN
    val isImage: Boolean get() = this == JPG || this == LONG_IMAGE

    /** True for the formats the office writers make from a page's layout (M5 5.3). */
    val isOffice: Boolean get() = this in OFFICE_FORMATS

    companion object {
        fun fromId(id: String): ExportFormat = entries.firstOrNull { it.id == id } ?: PDF

        private val OFFICE_FORMATS: Set<ExportFormat> = setOf(DOCX, PPTX, HTML, MARKDOWN, JSON, EPUB)
    }
}

/**
 * Which pages an export covers (FR-SND-001).
 *
 * It is a value rather than a pair of indices so it can be written in a URL, compared in a test and
 * carried in a `ShareRoute` without ambiguity.
 */
sealed interface PageRange {
    data object All : PageRange

    data class Single(val index: Int) : PageRange

    /** An inclusive 1-based range, as the user types it: "2-3" means pages 2 and 3. */
    data class Span(val from: Int, val to: Int) : PageRange

    /** The 0-based page indices this range selects from a document of [pageCount] pages. */
    fun indices(pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val last = pageCount - 1
        return when (this) {
            All -> {
                (0..last).toList()
            }

            is Single -> {
                listOf(index.coerceIn(0, last))
            }

            is Span -> {
                val start = (minOf(from, to) - 1).coerceIn(0, last)
                val end = (maxOf(from, to) - 1).coerceIn(0, last)
                (start..end).toList()
            }
        }
    }

    /** True when the range would cover every page, which lets an exporter skip a page copy. */
    fun coversAll(pageCount: Int): Boolean = indices(pageCount).size == pageCount

    fun key(): String = when (this) {
        All -> "all"
        is Single -> "p$index"
        is Span -> "$from-$to"
    }

    companion object {
        /**
         * Parses what a user types: `""`, `all`, `3`, `2-5`, `5-2`. An unreadable string is [All]
         * rather than an error, because a mistyped range must not fail an export.
         */
        fun parse(text: String?): PageRange {
            val trimmed = text?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) return All
            val single = trimmed.toIntOrNull()
            if (single != null) return if (single <= 0) All else Single(single - 1)
            val parts = trimmed.split('-', limit = 2)
            if (parts.size == 2) {
                val from = parts[0].trim().toIntOrNull() ?: return All
                val to = parts[1].trim().toIntOrNull() ?: return All
                if (from <= 0 || to <= 0) return All
                return Span(from, to)
            }
            return All
        }
    }
}

/**
 * One page of an export, rendered to the picture the format needs.
 *
 * The picture is **read when it is asked for**, not when the page is listed (M1 1.24): an export of a hundred pages lists a hundred
 * pages and holds one picture at a time while the writer adds them, so a long document does not have to fit in memory twice. Asking
 * again reads again. A page made of bytes already in hand (a test, a re-encoded page) gives those.
 */
class ExportPage(
    val index: Int,
    /** Reads the JPEG bytes of the rendered page. For a scan of originals this is the original itself. */
    private val load: () -> ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    /** The page's recipe, so a PDF can embed the page geometry the user sees. */
    val recipe: Recipe = Recipe(),
    /**
     * The page as one bit per pixel (`1` white, rows padded to a byte), when the export asked for [ExportSpec.oneBit].
     * Then [jpeg] is empty and [widthPx] and [heightPx] are the bitmap's.
     */
    val bilevel: ByteArray? = null,
    /**
     * The size of the page as rendered, which is what decides how large the page is on paper.
     *
     * Not [widthPx]: an export that scales a page down to fit a size cap must not also make it a smaller sheet, so the
     * page keeps the geometry of the render it came from.
     */
    val sheetWidthPx: Int = widthPx,
    val sheetHeightPx: Int = heightPx,
) {
    /** A page whose picture is already in hand. */
    constructor(
        index: Int,
        jpeg: ByteArray,
        widthPx: Int,
        heightPx: Int,
        recipe: Recipe = Recipe(),
        bilevel: ByteArray? = null,
        sheetWidthPx: Int = widthPx,
        sheetHeightPx: Int = heightPx,
    ) : this(index, { jpeg }, widthPx, heightPx, recipe, bilevel, sheetWidthPx, sheetHeightPx)

    /** The JPEG bytes of the rendered page, read now. */
    val jpeg: ByteArray get() = load()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExportPage) return false
        return index == other.index &&
            jpeg.contentEquals(other.jpeg) &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            recipe == other.recipe &&
            sheetWidthPx == other.sheetWidthPx &&
            sheetHeightPx == other.sheetHeightPx &&
            (bilevel?.contentEquals(other.bilevel ?: return false) ?: (other.bilevel == null))
    }

    override fun hashCode(): Int {
        var result = index
        result = 31 * result + jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + recipe.hashCode()
        result = 31 * result + (bilevel?.contentHashCode() ?: 0)
        result = 31 * result + sheetWidthPx
        result = 31 * result + sheetHeightPx
        return result
    }
}

/** What an export produced. */
data class ExportArtifact(
    /** Absolute path of the produced file; a ZIP's members live inside it. */
    val path: String,
    val format: ExportFormat,
    val mimeType: String,
    val sizeBytes: Long,
    /** The name to offer in the share sheet or the file picker, without a directory. */
    val displayName: String,
    /** The size cap this export was asked to fit under ("Fit under X"), or null when it had none. */
    val capBytes: Long? = null,
    /** How many files the export is: more than one when a PDF was cut into parts to fit [capBytes] (M1 1.11-07). */
    val parts: Int = 1,
) {
    /** The `FileProvider` URI path segment, relative to the export cache root. */
    val fileName: String get() = path.substringAfterLast('/')

    /**
     * True when a cap was asked for and this is the smallest the search could make, which is still over it. The sheet
     * says so rather than offering the file as though it fitted (FR-PDF-005).
     */
    val missedCap: Boolean get() = capBytes != null && parts == 1 && sizeBytes > capBytes
}

/** A failure an exporter reports instead of throwing. */
class ExportException(
    val reasonKey: String,
    override val cause: Throwable? = null,
) : Exception(reasonKey, cause)

private fun String.sha256Hex(): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    return digest.digest(toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
