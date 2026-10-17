// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.viewer.PdfActiveContent
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfConformance
import app.openscanner.engine.pdf.viewer.PdfFont
import app.openscanner.engine.pdf.viewer.PdfInspection
import app.openscanner.engine.pdf.viewer.PdfLayer
import app.openscanner.engine.pdf.viewer.PdfPageUsage
import app.openscanner.engine.pdf.viewer.PdfPermissions

/**
 * Turns the document tools' flat arrays into the engine's types (M4 4.4).
 *
 * Pure Kotlin, so every shape the native side can produce is covered by a host test. A value of the wrong type or a missing key
 * reads as its empty answer (no text, no count, no claim), never as a crash: a PDF that MuPDF opens but whose inspector facts are
 * odd must still open.
 */
internal object PdfToolsMapping {
    /** Two objects per layer: the name and whether it is shown. A damaged pair is dropped. */
    fun layers(raw: Array<Any?>): List<PdfLayer> {
        val layers = ArrayList<PdfLayer>(raw.size / LAYER_STRIDE)
        var at = 0
        var index = 0
        while (at + LAYER_STRIDE <= raw.size) {
            val name = raw[at] as? String
            val visible = raw[at + 1] as? Boolean
            if (name != null && visible != null) {
                layers += PdfLayer(index = index, name = name.trim(), visible = visible)
            }
            index++
            at += LAYER_STRIDE
        }
        return layers
    }

    /** Three objects per embedded file: the name, the MIME type and the size (-1 when the file does not say). */
    fun attachments(raw: Array<Any?>): List<PdfAttachment> {
        val files = ArrayList<PdfAttachment>(raw.size / ATTACHMENT_STRIDE)
        var at = 0
        var index = 0
        while (at + ATTACHMENT_STRIDE <= raw.size) {
            val name = raw[at] as? String
            val mime = raw[at + 1] as? String
            val size = raw[at + 2] as? Int
            if (name != null && mime != null && size != null) {
                files += PdfAttachment(
                    index = index,
                    name = name.ifBlank { "attachment-${index + 1}" },
                    mimeType = mime,
                    size = size.takeIf { it >= 0 }?.toLong(),
                )
            }
            index++
            at += ATTACHMENT_STRIDE
        }
        return files
    }

    /** Three objects per font: the base name, the subtype and whether its program is embedded. */
    fun fonts(raw: Array<Any?>): List<PdfFont> {
        val fonts = ArrayList<PdfFont>(raw.size / FONT_STRIDE)
        var at = 0
        while (at + FONT_STRIDE <= raw.size) {
            val name = raw[at] as? String
            val subtype = raw[at + 1] as? String
            val embedded = raw[at + 2] as? Boolean
            if (name != null && subtype != null && embedded != null) {
                fonts += PdfFont(name = name.ifBlank { "(unnamed)" }, subtype = subtype, embedded = embedded)
            }
            at += FONT_STRIDE
        }
        return fonts
    }

    /**
     * The inspector's facts from the key and value pairs. Each key is looked up by name; a missing or wrongly typed value reads as
     * its empty answer. [fonts] are the font dictionaries, deduplicated by name and embedding. [attachments] are used for the
     * count of executable embedded files.
     */
    fun inspection(raw: Array<Any?>, fonts: List<PdfFont>, attachments: List<PdfAttachment>): PdfInspection {
        val values = HashMap<String, Any?>(raw.size)
        var at = 0
        while (at + 1 < raw.size) {
            val key = raw[at] as? String
            if (key != null) values[key] = raw[at + 1]
            at += 2
        }
        fun text(key: String): String = (values[key] as? String)?.trim().orEmpty()
        fun count(key: String): Int = (values[key] as? Int)?.coerceAtLeast(0) ?: 0
        fun flag(key: String): Boolean = values[key] as? Boolean ?: false
        val permissions = PdfPermissions(
            print = flag("canPrint"),
            copy = flag("canCopy"),
            edit = flag("canEdit"),
            annotate = flag("canAnnotate"),
            fillForms = flag("canFillForms"),
            assemble = flag("canAssemble"),
        )
        val active = PdfActiveContent(
            javascript = count("javascriptCount"),
            openActionScript = flag("openActionScript"),
            launch = count("launchCount"),
            uri = count("uriCount"),
            submit = count("submitCount"),
            executableAttachments = PdfActiveContent.countExecutables(attachments),
            additionalActions = count("additionalActionCount"),
            hasForms = flag("hasAcroForm") || count("formFieldCount") > 0,
        )
        return PdfInspection(
            version = text("version"),
            encryption = text("encryption"),
            producer = text("producer"),
            creator = text("creator"),
            title = text("title"),
            author = text("author"),
            subject = text("subject"),
            keywords = text("keywords"),
            creationDate = text("creationDate"),
            modDate = text("modDate"),
            conformance = PdfConformance(pdfA = count("pdfA"), pdfUa = count("pdfUa")),
            permissions = permissions,
            objectCount = count("objectCount"),
            fonts = distinctFonts(fonts),
            imageCount = count("imageCount"),
            embeddedFileCount = count("embeddedFileCount"),
            formFieldCount = count("formFieldCount"),
            activeContent = active,
        )
    }

    /**
     * A page's usage: the image count (Integer, 0 when it is missing or damaged), then three objects a font. A font is kept only
     * when its name and subtype are both there.
     */
    fun pageUsage(page: Int, raw: Array<Any?>): PdfPageUsage {
        val images = (raw.getOrNull(0) as? Int)?.coerceAtLeast(0) ?: 0
        val fonts = ArrayList<PdfFont>()
        var at = 1
        while (at + FONT_STRIDE <= raw.size) {
            val name = raw[at] as? String
            val subtype = raw[at + 1] as? String
            val embedded = raw[at + 2] as? Boolean
            if (name != null && subtype != null && embedded != null) {
                fonts += PdfFont(name = name.ifBlank { "(unnamed)" }, subtype = subtype, embedded = embedded)
            }
            at += FONT_STRIDE
        }
        return PdfPageUsage(page = page, images = images, fonts = distinctFonts(fonts))
    }

    /** Each font once per name and embedding: a font a document lists on many pages is one line for the person. */
    fun distinctFonts(fonts: List<PdfFont>): List<PdfFont> = fonts.distinctBy { Triple(it.name, it.subtype, it.embedded) }

    private const val LAYER_STRIDE = 2
    private const val ATTACHMENT_STRIDE = 3
    private const val FONT_STRIDE = 3
}
