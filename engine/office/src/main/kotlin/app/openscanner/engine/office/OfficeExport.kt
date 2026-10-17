// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

/**
 * The formats a document can be converted to (M5 5.3). Each has its file extension and its media type.
 *
 * [MARKDOWN] is the one format that is more than one file: the note and the pictures it links, which are written into the folder the
 * person chose. Every other format is a single file.
 */
enum class OfficeFormat(val extension: String, val mimeType: String) {
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    HTML("html", "text/html"),
    MARKDOWN("md", "text/markdown"),
    JSON("json", "application/json"),
    EPUB("epub", "application/epub+zip"),
    ;

    /** True when the export is a folder of files (the note and its pictures) rather than one file. */
    val isFolder: Boolean get() = this == MARKDOWN
}

/** Turns a document into the files of one [OfficeFormat] (M5 5.3). Pure: the same document gives the same bytes. */
object OfficeExport {
    /**
     * The files a [format] export of [document] makes, named from [baseName] (the document's title, say). The name is cleaned of the
     * characters a file name cannot hold, so it is safe in any folder.
     */
    fun files(format: OfficeFormat, document: OfficeDocument, baseName: String): List<OfficeFile> {
        val stem = fileStem(baseName)
        return when (format) {
            OfficeFormat.DOCX -> listOf(OfficeFile("$stem.${format.extension}", format.mimeType, DocxWriter.write(document)))
            OfficeFormat.PPTX -> listOf(OfficeFile("$stem.${format.extension}", format.mimeType, PptxWriter.write(document)))
            OfficeFormat.HTML -> listOf(
                OfficeFile("$stem.${format.extension}", format.mimeType, HtmlWriter.write(document).toByteArray(Charsets.UTF_8)),
            )

            OfficeFormat.MARKDOWN -> {
                val slug = OfficeText.slug(baseName)
                val note = MarkdownWriter.write(document, slug)
                listOf(OfficeFile("$stem.${format.extension}", format.mimeType, note.toByteArray(Charsets.UTF_8))) +
                    MarkdownWriter.pictureFiles(document, slug)
            }

            OfficeFormat.JSON -> listOf(
                OfficeFile("$stem.${format.extension}", format.mimeType, StructuredJson.write(document).toByteArray(Charsets.UTF_8)),
            )

            OfficeFormat.EPUB -> listOf(OfficeFile("$stem.${format.extension}", format.mimeType, EpubWriter.write(document)))
        }
    }

    /** A file name without the characters a file name cannot hold, never empty, and short enough for any file system. */
    fun fileStem(baseName: String): String {
        val cleaned = baseName.map { c ->
            if (c in FORBIDDEN || c.code < CONTROL_LIMIT) '-' else c
        }.joinToString("").replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        return cleaned.take(MAX_STEM).ifEmpty { "Document" }
    }

    private const val FORBIDDEN = "\\/:*?\"<>|"
    private const val CONTROL_LIMIT = 0x20
    private const val MAX_STEM = 120
}
