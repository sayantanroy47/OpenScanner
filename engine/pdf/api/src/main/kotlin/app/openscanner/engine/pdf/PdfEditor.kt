// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * The PDF editor (M3 phase 3.5, ADR-0002, ARD 10): it reads PDF files that already exist, and writes new ones or edits them
 * in place. It is the seam between the page tools (merge, split, reorder, compress, protect) and MuPDF, so the tools never
 * see a page tree or a stream.
 *
 * Every write goes through a temporary file that is flushed and renamed over the destination, so the destination is the old
 * file or the whole new one (FR-PDF-008). Pages are addressed by their zero-based index in the source document.
 */
interface PdfEditor {
    /**
     * Opens [path] and describes it: its pages, bookmarks and permissions. A file that needs a password is reported as such,
     * not as unreadable, so the caller can ask for it.
     */
    suspend fun inspect(path: String, password: String?): PdfOpenResult

    /**
     * Writes a new PDF made of the pages of [PdfAssembly.sources], in order, to [PdfAssembly.destination].
     *
     * The output is encrypted only when [PdfAssembly.protection] is set; otherwise it is written without a password even when
     * a source had one, which is how an unlocked copy is made.
     */
    suspend fun assemble(assembly: PdfAssembly): PdfWriteResult

    /**
     * Keeps only [pages] of the file at [path], in that order and turned to each page's rotation, and saves the change into
     * the file. The file is written again whole, in one revision, so a page that was removed cannot be brought back from the
     * file's older bytes; it replaces the old file only once it is complete.
     *
     * Returns [PdfInPlaceResult.NeedsRewrite] when the file's page tree cannot be edited in place; the caller then writes a
     * new file with [assemble] instead. The file is left as it was in that case.
     */
    suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult

    /** The images each page of the file draws through its own resources, in page order (phase 5.5, FR-PDF-020). */
    suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>>

    /** The text lines of page [pageIndex] of the file, in reading order (phase 5.5, FR-PDF-012). */
    suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>>

    /**
     * Applies [edits] to the file at [path], in order, and saves them into the file (FR-PDF-012). The file is changed only when every
     * edit succeeds: a missing glyph or any other failure leaves it as it was. The caller takes a version snapshot first. An
     * incremental save appends to the file; a redaction, or a file that cannot be saved incrementally, is written whole.
     */
    suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult
}

/** What [PdfEditor.inspect] found in a readable file. */
data class PdfInfo(
    val pageCount: Int,
    val pages: List<PdfPageInfo>,
    val bookmarks: List<PdfBookmark>,
    val encrypted: Boolean,
    val permissions: PdfPermissions,
)

/**
 * One page as the editor sees it: its size in points **as shown**, measured in the crop box with the page's own /Rotate (and
 * /UserUnit) already applied, and its effective rotation (0, 90, 180, 270). A portrait page stored 612 x 792 with /Rotate 90 is
 * 792 x 612 here with rotation 90. Callers must not swap the sides for [rotation] again.
 */
data class PdfPageInfo(val widthPt: Float, val heightPt: Float, val rotation: Int)

/** A bookmark: its title, the page it opens (zero-based, -1 when it names a page the file does not have), and its depth. */
data class PdfBookmark(val title: String, val pageIndex: Int, val depth: Int)

/** The outcome of [PdfEditor.inspect]. */
sealed interface PdfOpenResult {
    data class Opened(val info: PdfInfo) : PdfOpenResult

    /** The file is encrypted and no password was given. */
    data object PasswordRequired : PdfOpenResult

    /** The file is encrypted and the password given does not open it. */
    data object WrongPassword : PdfOpenResult

    /** The file cannot be read as a PDF. */
    data class Unreadable(val reasonKey: String) : PdfOpenResult
}

/**
 * The page index that stands for a blank page in a [PdfSourcePage] (phase 3.5, insert blank page). The writer makes a page of
 * [BLANK_PAGE_WIDTH_PT] by [BLANK_PAGE_HEIGHT_PT] points with nothing on it; the source it is listed under is only where the
 * page sits in the order.
 */
const val BLANK_PAGE_INDEX = -1

/** A blank page's size in points: US Letter. */
const val BLANK_PAGE_WIDTH_PT = 612f

/** A blank page's height in points: US Letter. */
const val BLANK_PAGE_HEIGHT_PT = 792f

/**
 * One page of a source, in the order it appears in the output, turned to [rotation] degrees (0, 90, 180 or 270).
 *
 * [crop], when set, is the part of the page the output shows, in the page as a viewer displays it (after [rotation]); the writer
 * stores it as the page's crop box, so the rest of the page stays in the file (phase 5.1, FR-PDF-011, 015). A blank page ignores it.
 */
data class PdfSourcePage(val index: Int, val rotation: Int, val crop: PdfCropRegion? = null)

/** A rectangle of a page as it is displayed, in points from its lower-left corner. */
data class PdfCropRegion(val x0: Float, val y0: Float, val x1: Float, val y1: Float)

/** A file the output's pages come from. [password] is needed only when the file is encrypted. */
data class PdfSource(val path: String, val password: String?, val pages: List<PdfSourcePage>)

/**
 * The encryption of an output (AES-256, PDF 2.0 security). [userPassword] opens the file; an empty one lets anyone open it
 * while [permissions] still apply. [ownerPassword] changes the permissions and must not be empty, because a file whose owner
 * password is empty has no owner to hold the restrictions.
 */
data class PdfProtection(
    val userPassword: String,
    val ownerPassword: String,
    val permissions: PdfPermissions,
)

/** The tone an output's images are written in (FR-PDF-004). [code] is the value the native writer takes. */
enum class PdfColorMode(val code: Int) {
    /** The images keep their colour. */
    KEEP(0),

    /** Colour images become grey, written as grey JPEG. */
    GRAYSCALE(1),

    /** Colour and grey images become black and white: one bit per pixel, CCITT Group 4. */
    BLACK_AND_WHITE(2),
}

/**
 * How an output's embedded images are recompressed (FR-PDF-004): colour and grey images are downsampled to [maxDpi] where
 * they are larger, and re-encoded as JPEG at [jpegQuality] (1 to 100). Bilevel images are left as they are. [colorMode] changes
 * their tone first: to grey, or to black and white (in which case [jpegQuality] is not used).
 */
data class PdfCompression(
    val maxDpi: Int,
    val jpegQuality: Int,
    val colorMode: PdfColorMode = PdfColorMode.KEEP,
    /** Per-image settings, applied before the file-wide ones (phase 5.5, FR-PDF-020). Page indexes are the output's. */
    val imageTargets: List<PdfImageTarget> = emptyList(),
    /** Subset the embedded fonts to the glyphs the output draws. */
    val subsetFonts: Boolean = false,
    /** Pack the small objects into object streams. */
    val objectStreams: Boolean = false,
    /** Remove the page thumbnails. */
    val dropThumbnails: Boolean = false,
) {
    init {
        require(maxDpi in MIN_DPI..MAX_DPI) { "maxDpi $maxDpi is outside $MIN_DPI..$MAX_DPI" }
        require(jpegQuality in MIN_QUALITY..MAX_QUALITY) { "jpegQuality $jpegQuality is outside $MIN_QUALITY..$MAX_QUALITY" }
    }

    companion object {
        const val MIN_DPI = 36
        const val MAX_DPI = 1200
        const val MIN_QUALITY = 1
        const val MAX_QUALITY = 100
    }
}

/**
 * A new PDF to write.
 *
 * @property bookmarks the outline of the output; each [PdfBookmark.pageIndex] is a page of the output, not of a source.
 * @property protection null for an unencrypted output.
 * @property compression null to keep the images as they are.
 */
data class PdfAssembly(
    val destination: String,
    val title: String,
    val sources: List<PdfSource>,
    val bookmarks: List<PdfBookmark> = emptyList(),
    val protection: PdfProtection? = null,
    val compression: PdfCompression? = null,
    /** Called after each page is written, with how many are done of how many, for real progress (Milestone R, R.14). */
    val onPage: ((done: Int, total: Int) -> Unit)? = null,
)

/** The outcome of [PdfEditor.editInPlace]. */
sealed interface PdfInPlaceResult {
    /** The file was saved; [sizeBytes] is its size after the save, which grows by the appended changes. */
    data class Saved(val sizeBytes: Long) : PdfInPlaceResult

    /** The page tree cannot be edited in place, so the caller writes a new file. The original file is unchanged. */
    data object NeedsRewrite : PdfInPlaceResult

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : PdfInPlaceResult
}

/**
 * What a PDF is allowed to do once it is opened with a password (FR-PDF-007). Each flag is the PDF permission of the same
 * name; [toBits] and [fromBits] convert to the bit field the file stores (PDF 2.0 table 22).
 */
data class PdfPermissions(
    val print: Boolean = true,
    val modify: Boolean = true,
    val copy: Boolean = true,
    val annotate: Boolean = true,
    val fillForms: Boolean = true,
    val accessibility: Boolean = true,
    val assemble: Boolean = true,
    val printHighQuality: Boolean = true,
) {
    /** The permission bits, with the reserved bits (1 and 2 clear, 7 and 8 set) as the standard requires. */
    fun toBits(): Int {
        var bits = RESERVED_SET_BITS
        if (print) bits = bits or BIT_PRINT
        if (modify) bits = bits or BIT_MODIFY
        if (copy) bits = bits or BIT_COPY
        if (annotate) bits = bits or BIT_ANNOTATE
        if (fillForms) bits = bits or BIT_FILL_FORMS
        if (accessibility) bits = bits or BIT_ACCESSIBILITY
        if (assemble) bits = bits or BIT_ASSEMBLE
        if (printHighQuality) bits = bits or BIT_PRINT_HIGH_QUALITY
        return bits
    }

    companion object {
        const val BIT_PRINT = 1 shl 2
        const val BIT_MODIFY = 1 shl 3
        const val BIT_COPY = 1 shl 4
        const val BIT_ANNOTATE = 1 shl 5
        const val BIT_FILL_FORMS = 1 shl 8
        const val BIT_ACCESSIBILITY = 1 shl 9
        const val BIT_ASSEMBLE = 1 shl 10
        const val BIT_PRINT_HIGH_QUALITY = 1 shl 11

        /**
         * The reserved bits the standard fixes: bits 7 and 8 set, bits 1 and 2 clear, and bits 13 to 32 set (0xFFFFF0C0).
         * Written as a signed Int because that is the width the file stores.
         */
        const val RESERVED_SET_BITS = -3904

        /** Everything allowed: the permissions of a file with no restrictions. */
        val ALL = PdfPermissions()

        /** Only viewing: no print, copy, edit, annotate, form or assembly. */
        val VIEW_ONLY = PdfPermissions(
            print = false,
            modify = false,
            copy = false,
            annotate = false,
            fillForms = false,
            accessibility = true,
            assemble = false,
            printHighQuality = false,
        )

        fun fromBits(bits: Int): PdfPermissions = PdfPermissions(
            print = has(bits, BIT_PRINT),
            modify = has(bits, BIT_MODIFY),
            copy = has(bits, BIT_COPY),
            annotate = has(bits, BIT_ANNOTATE),
            fillForms = has(bits, BIT_FILL_FORMS),
            accessibility = has(bits, BIT_ACCESSIBILITY),
            assemble = has(bits, BIT_ASSEMBLE),
            printHighQuality = has(bits, BIT_PRINT_HIGH_QUALITY),
        )

        private fun has(bits: Int, bit: Int): Boolean = (bits and bit) != 0
    }
}

/** MuPDF's encryption methods, as numbered in its `pdf_write_options.do_encrypt`. */
object PdfEncryption {
    /** Write without encryption (PDF_ENCRYPT_NONE). */
    const val NONE = 1

    /** AES-256 (PDF_ENCRYPT_AES_256). */
    const val AES_256 = 5
}
