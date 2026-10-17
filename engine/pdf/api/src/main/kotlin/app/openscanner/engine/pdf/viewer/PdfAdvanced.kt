// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

/**
 * The tools of the viewer pro phase (M4 4.4): layers, embedded files, the document inspector and the active-content scan.
 *
 * They are a separate interface from [PdfDocument], so the reader's contract for pages and tiles stays what it was. A document
 * that is not a PDF answers every question with nothing. The engine implements both interfaces on one document; a caller asks
 * for this one with `as? PdfAdvancedDocument`.
 */
interface PdfAdvancedDocument {
    /** The inspector's facts about the file: its version, producer, fonts, images, encryption, permissions and active content. */
    suspend fun inspection(): PdfInspection

    /** The optional content groups (layers) in the order the document lists them. Empty when it has none. */
    suspend fun layers(): List<PdfLayer>

    /**
     * Shows or hides one layer. The change is made on the document, so the pages drawn after it show the layer as it now is.
     * An index the document does not have is refused without a change.
     */
    suspend fun setLayerVisible(index: Int, visible: Boolean)

    /** The embedded files, in the order the document lists them. */
    suspend fun attachments(): List<PdfAttachment>

    /** The bytes of embedded file [index] (its [PdfAttachment.index]), or null when it cannot be read. */
    suspend fun attachmentBytes(index: Int): ByteArray?

    /**
     * Adds an embedded file to the document in memory, replacing one of the same name. Nothing is written until
     * [saveEditsInPlace]. False when the file could not be added.
     */
    suspend fun addAttachment(name: String, mimeType: String, bytes: ByteArray): Boolean

    /** Removes embedded file [index] in memory. False when there is no such file or it could not be removed. */
    suspend fun deleteAttachment(index: Int): Boolean

    /**
     * Appends the edits made in memory to the file this document was opened from, as an incremental update: the bytes already
     * in the file are kept. Only a copy the app owns may be given to this: the caller makes the copy, edits it, saves it here, and
     * replaces the original once this returns true.
     */
    suspend fun saveEditsInPlace(): Boolean

    /** The fonts and images page [index] uses, from its resources (FR-VWR-017). */
    suspend fun pageUsage(index: Int): PdfPageUsage
}

/** What one page draws with: the number of images it uses and the fonts in its resources. */
data class PdfPageUsage(val page: Int, val images: Int, val fonts: List<PdfFont>)

/** One optional content group, and whether it is shown. */
data class PdfLayer(val index: Int, val name: String, val visible: Boolean)

/** One embedded file. [size] is null when the file does not say how large it is. */
data class PdfAttachment(val index: Int, val name: String, val mimeType: String, val size: Long?)

/** A font the document names: its base name, its subtype (`Type1`, `TrueType`, `Type0`) and whether its program is embedded. */
data class PdfFont(val name: String, val subtype: String, val embedded: Boolean)

/** What the document's permissions allow (FR-VWR-017): printing, copying text, editing, annotating, filling forms, assembling. */
data class PdfPermissions(
    val print: Boolean,
    val copy: Boolean,
    val edit: Boolean,
    val annotate: Boolean,
    val fillForms: Boolean,
    val assemble: Boolean,
) {
    companion object {
        /** Everything allowed: what an unencrypted document grants. */
        val ALL: PdfPermissions = PdfPermissions(
            print = true,
            copy = true,
            edit = true,
            annotate = true,
            fillForms = true,
            assemble = true,
        )
    }
}

/**
 * Conformance claims in the XMP metadata. [pdfA] and [pdfUa] are the part a claim names (1 to 4 for PDF/A, 1 for PDF/UA), or 0
 * when the document makes no claim. These are what the file says about itself, not a validation of it.
 */
data class PdfConformance(val pdfA: Int, val pdfUa: Int)

/**
 * The inspector's facts (FR-VWR-017). Text fields are empty when the document does not set them. [fonts] lists each font
 * dictionary once per name and embedding (a document can list a font on many pages). [activeContent] is what the active-content
 * banner shows (FR-VWR-018).
 */
data class PdfInspection(
    val version: String,
    val encryption: String,
    val producer: String,
    val creator: String,
    val title: String,
    val author: String,
    val subject: String,
    val keywords: String,
    val creationDate: String,
    val modDate: String,
    val conformance: PdfConformance,
    val permissions: PdfPermissions,
    val objectCount: Int,
    val fonts: List<PdfFont>,
    val imageCount: Int,
    val embeddedFileCount: Int,
    val formFieldCount: Int,
    val activeContent: PdfActiveContent,
)

/**
 * What in the file can act: scripts, launch and submit actions, links to outside addresses, embedded files that are programs,
 * forms, and additional-action triggers. Each count is what the file lists, not what is run: the app never runs any of them.
 */
data class PdfActiveContent(
    val javascript: Int,
    val openActionScript: Boolean,
    val launch: Int,
    val uri: Int,
    val submit: Int,
    val executableAttachments: Int,
    val additionalActions: Int,
    val hasForms: Boolean,
) {
    /** True when anything here could act, so the viewer shows the banner and offers safe mode. */
    val hasAny: Boolean
        get() = javascript > 0 || openActionScript || launch > 0 || uri > 0 || submit > 0 ||
            executableAttachments > 0 || additionalActions > 0 || hasForms

    /** True when something here could run code or start a program: the banner says so in stronger words. */
    val runsCode: Boolean
        get() = javascript > 0 || openActionScript || launch > 0 || submit > 0 || executableAttachments > 0

    companion object {
        /** The extensions of embedded files that are programs or scripts, which a reader must not open by accident. */
        val EXECUTABLE_EXTENSIONS: Set<String> = setOf(
            "exe", "bat", "cmd", "com", "scr", "msi", "ps1", "vbs", "js", "jse", "wsf", "sh", "jar", "dll", "app", "apk",
        )

        /** Counts the executable attachments of [attachments] by their extension. */
        fun countExecutables(attachments: List<PdfAttachment>): Int = attachments.count { attachment ->
            val dot = attachment.name.lastIndexOf('.')
            dot >= 0 && attachment.name.substring(dot + 1).lowercase() in EXECUTABLE_EXTENSIONS
        }
    }
}
