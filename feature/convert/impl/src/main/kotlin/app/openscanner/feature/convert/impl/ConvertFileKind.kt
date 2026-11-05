// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.navigation.FlowKind

/**
 * The kinds of file the one "Convert a file" picker can read (R.6 gap). A file is read from its name's extension first, because a
 * system picker often names a book or a comic with a generic type, and from its MIME type when the name says nothing.
 *
 * Pure, so the rules that send a file to a converter are tested on the JVM.
 */
enum class ConvertFileKind(val flow: FlowKind?) {
    PDF(null),
    IMAGE(null),
    PLAIN_TEXT(FlowKind.PLAIN_TEXT),
    MARKDOWN(FlowKind.MARKDOWN),
    HTML(FlowKind.HTML),
    EPUB(FlowKind.EPUB),
    FB2(FlowKind.FB2),
    MOBI(FlowKind.MOBI),
    XPS(FlowKind.XPS),
    COMIC(FlowKind.COMIC),

    /** A Word, Excel or PowerPoint file. It is not converted here: an Office app opens it, and prints it to PDF (A5-010). */
    OFFICE(null),
    UNSUPPORTED(null),
    ;

    companion object {
        private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")

        /**
         * TIFF, which Android has no decoder for: every picture of it was skipped and the person read "No pictures could be read". It is
         * named as a kind this app cannot convert instead, before anything is copied.
         */
        private val tiffExtensions = setOf("tif", "tiff")

        /**
         * The Office formats the app does not read: a document, a sheet and a deck, in the current form, the older binary form and the
         * OpenDocument form, and rich text. Each is handed to an app that opens it.
         */
        val OFFICE_EXTENSIONS = setOf("docx", "xlsx", "pptx", "doc", "xls", "ppt", "odt", "ods", "odp", "rtf")

        /** The MIME types of [OFFICE_EXTENSIONS], for a file whose name says nothing. */
        val OFFICE_MIME_TYPES = setOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/msword",
            "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.presentation",
            "application/rtf",
            "text/rtf",
        )

        /** The kind of a file with [name] and [mimeType]; either may be null, and a file neither names is [UNSUPPORTED]. */
        fun of(name: String?, mimeType: String?): ConvertFileKind {
            val extension = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            return when {
                extension == "pdf" || mime == "application/pdf" -> PDF
                extension == "epub" || mime == "application/epub+zip" -> EPUB
                extension == "fb2" || mime == "application/x-fictionbook+xml" -> FB2
                extension in setOf("mobi", "azw", "azw3") || mime == "application/x-mobipocket-ebook" -> MOBI
                extension in setOf("xps", "oxps") || mime in setOf("application/vnd.ms-xpsdocument", "application/oxps") -> XPS
                extension in setOf("cbz", "cbr") || mime in setOf("application/vnd.comicbook+zip", "application/vnd.comicbook-rar") -> COMIC
                extension in setOf("md", "markdown") || mime == "text/markdown" -> MARKDOWN
                extension in setOf("html", "htm", "xhtml") || mime in setOf("text/html", "application/xhtml+xml") -> HTML
                extension in OFFICE_EXTENSIONS || mime in OFFICE_MIME_TYPES -> OFFICE
                extension == "txt" || mime == "text/plain" -> PLAIN_TEXT
                extension in tiffExtensions || mime == "image/tiff" -> UNSUPPORTED
                extension in imageExtensions || mime.startsWith("image/") -> IMAGE
                else -> UNSUPPORTED
            }
        }
    }
}
