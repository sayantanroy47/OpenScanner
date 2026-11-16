// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

/**
 * The formats a document can be converted to (M5 5.3). Each has the extension and media type of the file it is delivered as.
 *
 * [MARKDOWN] is the one format that is more than one file: the note and the pictures it links. It is delivered as a ZIP of them, so
 * the note and its pictures stay together and unzip into an Obsidian vault as they are. Every other format is one file.
 */
enum class OfficeFormat(val extension: String, val mimeType: String) {
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    HTML("html", "text/html"),
    MARKDOWN("zip", "application/zip"),
    JSON("json", "application/json"),
    EPUB("epub", "application/epub+zip"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    TXT("txt", "text/plain"),
    ;

    /** True when the delivered file is a ZIP of several files (the note and its pictures) rather than one document. */
    val isBundle: Boolean get() = this == MARKDOWN
}

/** Turns a document into the files of one [OfficeFormat] (M5 5.3). Pure: the same document gives the same bytes. */
object OfficeExport {
    /**
     * The one file a [format] export of [document] is delivered as, named from [baseName]: the document itself, or for Markdown the
     * ZIP of its note and pictures.
     */
    fun deliverable(format: OfficeFormat, document: OfficeDocument, baseName: String): OfficeFile {
        val members = files(format, document, baseName)
        if (!format.isBundle) return members.single()
        val entries = members.map { OfficeZip.Entry(it.name, it.bytes) }
        return OfficeFile("${fileStem(baseName)}.${format.extension}", format.mimeType, OfficeZip.write(entries))
    }

    /**
     * The files a [format] export of [document] makes, named from [baseName] (the document's title, say). The name is cleaned of the
     * characters a file name cannot hold, so it is safe in any folder. A bundle format makes the files it is zipped from.
     */
    fun files(format: OfficeFormat, document: OfficeDocument, baseName: String): List<OfficeFile> {
        val stem = fileStem(baseName)
        return when (format) {
            OfficeFormat.DOCX -> {
                listOf(OfficeFile("$stem.${format.extension}", format.mimeType, DocxWriter.write(document)))
            }

            OfficeFormat.PPTX -> {
                listOf(OfficeFile("$stem.${format.extension}", format.mimeType, PptxWriter.write(document)))
            }

            OfficeFormat.HTML -> {
                listOf(
                    OfficeFile("$stem.${format.extension}", format.mimeType, HtmlWriter.write(document).toByteArray(Charsets.UTF_8)),
                )
            }

            OfficeFormat.MARKDOWN -> {
                val slug = OfficeText.slug(baseName)
                val note = MarkdownWriter.write(document, slug)
                listOf(OfficeFile("$stem.md", "text/markdown", note.toByteArray(Charsets.UTF_8))) +
                    MarkdownWriter.pictureFiles(document, slug)
            }

            OfficeFormat.JSON -> {
                listOf(
                    OfficeFile("$stem.${format.extension}", format.mimeType, StructuredJson.write(document).toByteArray(Charsets.UTF_8)),
                )
            }

            OfficeFormat.EPUB -> {
                listOf(OfficeFile("$stem.${format.extension}", format.mimeType, EpubWriter.write(document)))
            }

            OfficeFormat.XLSX -> {
                listOf(OfficeFile("$stem.${format.extension}", format.mimeType, XlsxWriter.write(OfficeSheets.of(document))))
            }

            OfficeFormat.TXT -> {
                listOf(
                    OfficeFile("$stem.${format.extension}", format.mimeType, PlainTextWriter.write(document).toByteArray(Charsets.UTF_8)),
                )
            }
        }
    }

    /** A file name without the characters a file name cannot hold, never empty, and short enough for any file system. */
    fun fileStem(baseName: String): String {
        val cleaned = baseName.map { c ->
            if (c in FORBIDDEN || c.code < CONTROL_LIMIT) '-' else c
        }.joinToString("").replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        return bounded(cleaned).trim().trimEnd('.').ifEmpty { "Document" }
    }

    /**
     * [name] cut at a whole character to [MAX_STEM] characters and [MAX_STEM_BYTES] bytes of UTF-8. A file system holds 255 bytes of
     * name: 120 characters of Chinese or Hindi are 360, and a note named after them could not be unzipped. A surrogate pair is never
     * cut in half.
     */
    private fun bounded(name: String): String {
        var end = 0
        var bytes = 0
        while (end < name.length) {
            val codePoint = name.codePointAt(end)
            val size = Character.charCount(codePoint)
            val utf8 = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (end + size > MAX_STEM || bytes + utf8 > MAX_STEM_BYTES) break
            end += size
            bytes += utf8
        }
        return name.substring(0, end)
    }

    private const val FORBIDDEN = "\\/:*?\"<>|"
    private const val CONTROL_LIMIT = 0x20
    private const val MAX_STEM = 120

    /** The bytes a stem may take: a name is at most 255, less room for the extension. */
    private const val MAX_STEM_BYTES = 200
}
