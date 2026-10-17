// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** One chapter of an EPUB: the path of its XHTML file in the archive, and the XHTML itself. */
class EpubChapter(val path: String, val html: String)

/**
 * An EPUB, read as a ZIP (FR-CNV-011): `META-INF/container.xml` names the package document, the package's spine lists the chapters
 * in reading order, and the manifest says where each file is. The chapters are read in the spine's order; a manifest item that is
 * not XHTML (a stylesheet, a font, a picture) is not a chapter, but a picture is kept for the chapter that uses it.
 *
 * A picture is found relative to the chapter that names it, the way a reader resolves a link, so `../images/a.png` in
 * `text/ch1.xhtml` is `images/a.png` in the archive. Nothing is read from outside the archive.
 */
class EpubBook private constructor(
    private val zip: ZipFile,
    /** The chapters in reading order. */
    val chapters: List<EpubChapter>,
) : Closeable {
    /** The picture at [path] in the archive, decoded to fit [maxWidthPt] by [maxHeightPt]; null when there is none. */
    fun picture(path: String, maxWidthPt: Int, maxHeightPt: Int): FlowPicture? {
        val entry = zip.getEntry(path) ?: return null
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        return decodePicture(bytes, maxWidthPt, maxHeightPt)
    }

    /** The picture lookup for [chapter]: `src` values are resolved from the chapter's own folder. */
    fun picturesOf(chapter: EpubChapter, maxWidthPt: Int, maxHeightPt: Int): PictureLookup = PictureLookup { src ->
        if (src.startsWith("data:", ignoreCase = true)) {
            null
        } else {
            picture(resolveEntry(chapter.path, src), maxWidthPt, maxHeightPt)
        }
    }

    override fun close() {
        zip.close()
    }

    companion object {
        private const val CONTAINER = "META-INF/container.xml"

        /**
         * Opens the EPUB at [file] and reads its chapters. Throws [IOException] when it is not a ZIP, has no package document, or the
         * package does not list any chapter.
         */
        fun open(file: File): EpubBook {
            val zip = ZipFile(file)
            try {
                val packagePath = packageDocumentPath(zip)
                val chapters = chaptersOf(zip, packagePath)
                if (chapters.isEmpty()) throw IOException("The EPUB has no readable chapters")
                return EpubBook(zip, chapters)
            } catch (failure: Exception) {
                zip.close()
                throw if (failure is IOException) failure else IOException("Not an EPUB", failure)
            }
        }

        /** The path of the package document (the OPF), from `container.xml`. */
        internal fun packageDocumentPath(zip: ZipFile): String {
            val container = zip.getEntry(CONTAINER) ?: throw IOException("The EPUB has no $CONTAINER")
            val parser = xmlPullParser(zip.getInputStream(container).use { it.readBytes() })
            forEachStart(parser) { name ->
                if (name == "rootfile") {
                    parser.getAttributeValue(null, "full-path")?.let { return it }
                }
            }
            throw IOException("The EPUB names no package document")
        }

        /** The XHTML chapters of the package at [packagePath], in spine order. */
        internal fun chaptersOf(zip: ZipFile, packagePath: String): List<EpubChapter> {
            val entry = zip.getEntry(packagePath) ?: throw IOException("The EPUB's package document is missing")
            val parser = xmlPullParser(zip.getInputStream(entry).use { it.readBytes() })
            val manifest = HashMap<String, Pair<String, String>>() // id -> (href, media type)
            val spine = ArrayList<String>()
            forEachStart(parser) { name ->
                when (name) {
                    "item" -> {
                        val id = parser.getAttributeValue(null, "id")
                        val href = parser.getAttributeValue(null, "href")
                        if (id != null && href != null) {
                            manifest[id] = href to (parser.getAttributeValue(null, "media-type") ?: "")
                        }
                    }

                    "itemref" -> parser.getAttributeValue(null, "idref")?.let { spine += it }
                    else -> Unit
                }
            }
            val base = packagePath.substringBeforeLast('/', "")
            return spine.mapNotNull { idref ->
                val (href, mediaType) = manifest[idref] ?: return@mapNotNull null
                val path = resolveEntry(if (base.isEmpty()) "" else "$base/", href)
                if (!isXhtml(mediaType, path)) return@mapNotNull null
                val bytes = zip.getEntry(path)?.let { zip.getInputStream(it).use { input -> input.readBytes() } } ?: return@mapNotNull null
                EpubChapter(path, HtmlFlow.bodyOf(decodeXml(bytes)))
            }
        }

        private fun isXhtml(mediaType: String, path: String): Boolean {
            val lower = path.lowercase()
            return mediaType.contains("xhtml") || mediaType.contains("html") ||
                lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
        }

        /** Calls [visit] with the local name of every start tag, in document order. */
        private inline fun forEachStart(parser: XmlPullParser, visit: (String) -> Unit) {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) visit(localName(parser.name))
                event = parser.next()
            }
        }
    }
}

/**
 * The archive path that [href] names, relative to [baseDirectory] (which is empty or ends in `/`). A fragment and a query are dropped,
 * percent-escapes are decoded, and `.` and `..` are resolved, so `../images/a%20b.png` from `text/` is `images/a b.png`.
 */
internal fun resolveEntry(baseDirectory: String, href: String): String {
    val clean = href.substringBefore('#').substringBefore('?')
    val path = if (clean.startsWith("/")) clean.removePrefix("/") else baseDirectory + clean
    val parts = ArrayList<String>()
    for (segment in unescape(path).split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += segment
        }
    }
    return parts.joinToString("/")
}

private fun unescape(text: String): String = PERCENT.replace(text) { match ->
    match.groupValues[1].toInt(16).toChar().toString()
}

private val PERCENT = Regex("""%([0-9A-Fa-f]{2})""")
