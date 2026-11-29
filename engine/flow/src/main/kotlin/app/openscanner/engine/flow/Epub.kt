// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import app.openscanner.core.model.replaceEach
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** One chapter of an EPUB: the path of its XHTML file in the archive, and the XHTML itself. */
class EpubChapter(val path: String, val html: String)

/**
 * One entry of an EPUB's contents: its title, the archive path of the file it opens (a fragment is dropped), and its level, where 0 is
 * the top. An entry names a file, not a place in it, so [EpubBook.chapters] are matched to entries by their path.
 */
class EpubNavPoint(val title: String, val path: String, val depth: Int)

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
    /** The book's contents in reading order, from its navigation document or NCX; empty when it has neither (see [navigationOf]). */
    val navigation: List<EpubNavPoint>,
) : Closeable {
    /** The picture at [path] in the archive, decoded to fit [maxWidthPt] by [maxHeightPt]; null when there is none. */
    fun picture(path: String, maxWidthPt: Int, maxHeightPt: Int): FlowPicture? {
        val entry = zip.getEntry(path) ?: return null
        val bytes = zip.readEntry(entry) ?: return null
        return decodePicture(bytes, maxWidthPt, maxHeightPt)
    }

    /** The picture lookup for [chapter]: `src` values are resolved from the chapter's own folder. */
    fun picturesOf(chapter: EpubChapter, maxWidthPt: Int, maxHeightPt: Int): PictureLookup {
        // The chapter's folder, with its trailing slash, is the base a relative `src` is resolved from.
        val folder = chapter.path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        return PictureLookup { src ->
            if (src.startsWith("data:", ignoreCase = true)) {
                null
            } else {
                picture(resolveEntry(folder, src), maxWidthPt, maxHeightPt)
            }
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
                // The contents only name the chapters: a book whose contents cannot be read is still read, without titles from them.
                val navigation = runCatching { navigationOf(zip, packagePath) }.getOrDefault(emptyList())
                return EpubBook(zip, chapters, navigation)
            } catch (failure: Exception) {
                zip.close()
                throw if (failure is IOException) failure else IOException("Not an EPUB", failure)
            }
        }

        /** The path of the package document (the OPF), from `container.xml`. */
        internal fun packageDocumentPath(zip: ZipFile): String {
            val container = zip.getEntry(CONTAINER) ?: throw IOException("The EPUB has no $CONTAINER")
            val parser = xmlPullParser(zip.readEntry(container) ?: throw IOException("The EPUB's container is too large"))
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
            val parser = xmlPullParser(zip.readEntry(entry) ?: throw IOException("The EPUB's package document is too large"))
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

                    "itemref" -> {
                        parser.getAttributeValue(null, "idref")?.let { spine += it }
                    }

                    else -> {
                        Unit
                    }
                }
            }
            val base = packagePath.substringBeforeLast('/', "")
            return spine.mapNotNull { idref ->
                val (href, mediaType) = manifest[idref] ?: return@mapNotNull null
                val path = resolveEntry(if (base.isEmpty()) "" else "$base/", href)
                if (!isXhtml(mediaType, path)) return@mapNotNull null
                val bytes = zip.getEntry(path)?.let { zip.readEntry(it) } ?: return@mapNotNull null
                EpubChapter(path, HtmlFlow.bodyOf(decodeXml(bytes)))
            }
        }

        /**
         * The contents of the package at [packagePath], in reading order. The navigation document (EPUB 3: the manifest item with the `nav`
         * property) is read when there is one, else the NCX (EPUB 2: the spine's `toc` item). Only the table of contents of the navigation
         * document is read, not its landmarks or page list. Empty when the book has neither.
         */
        internal fun navigationOf(zip: ZipFile, packagePath: String): List<EpubNavPoint> {
            val entry = zip.getEntry(packagePath) ?: return emptyList()
            val parser = xmlPullParser(zip.readEntry(entry) ?: return emptyList())
            val manifest = LinkedHashMap<String, ManifestItem>()
            var tocId: String? = null
            forEachStart(parser) { name ->
                when (name) {
                    "item" -> {
                        val id = parser.getAttributeValue(null, "id")
                        val href = parser.getAttributeValue(null, "href")
                        if (id != null && href != null) {
                            manifest[id] = ManifestItem(href, parser.getAttributeValue(null, "properties").orEmpty())
                        }
                    }

                    "spine" -> {
                        tocId = parser.getAttributeValue(null, "toc")
                    }

                    else -> {
                        Unit
                    }
                }
            }
            val base = packagePath.substringBeforeLast('/', "")
            fun pathOf(href: String): String = resolveEntry(if (base.isEmpty()) "" else "$base/", href)
            val navItem = manifest.values.firstOrNull { item -> item.properties.split(' ').contains("nav") }
            val ncxItem = tocId?.let { manifest[it] }
            val (documentPath, isNav) = when {
                navItem != null -> pathOf(navItem.href) to true
                ncxItem != null -> pathOf(ncxItem.href) to false
                else -> return emptyList()
            }
            val bytes = zip.getEntry(documentPath)?.let { zip.readEntry(it) } ?: return emptyList()
            val directory = if (documentPath.contains('/')) documentPath.substringBeforeLast('/') + "/" else ""
            val points = if (isNav) navPointsOfNav(bytes) else navPointsOfNcx(bytes)
            return points.map { EpubNavPoint(it.title, resolveEntry(directory, it.href), it.depth) }
        }

        /** The table of contents of an EPUB 3 navigation document: the links of its `nav` element of type `toc`, nested by their lists. */
        private fun navPointsOfNav(bytes: ByteArray): List<RawNavPoint> {
            val parser = xmlPullParser(bytes)
            val points = ArrayList<RawNavPoint>()
            var inToc = false
            var lists = 0
            var link: StringBuilder? = null
            var linkHref = ""
            var linkDepth = 0
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (localName(parser.name)) {
                        "nav" -> {
                            if (parser.attributeNamed("type")?.split(' ')?.contains("toc") == true) inToc = true
                        }

                        "ol", "ul" -> {
                            if (inToc) lists++
                        }

                        "a" -> {
                            if (inToc && link == null) {
                                val href = parser.getAttributeValue(null, "href")
                                if (href != null) {
                                    link = StringBuilder()
                                    linkHref = href
                                    linkDepth = (lists - 1).coerceAtLeast(0)
                                }
                            }
                        }
                    }

                    XmlPullParser.TEXT -> link?.append(parser.text)

                    XmlPullParser.END_TAG -> when (localName(parser.name)) {
                        "nav" -> inToc = false

                        "ol", "ul" -> if (inToc) lists--

                        "a" -> link?.let {
                            points += RawNavPoint(normaliseTitle(it.toString()), linkHref, linkDepth)
                            link = null
                        }
                    }
                }
                event = parser.next()
            }
            return points
        }

        /** The table of contents of an EPUB 2 NCX: each `navPoint` with its label and content, nested as the NCX nests them. */
        private fun navPointsOfNcx(bytes: ByteArray): List<RawNavPoint> {
            val parser = xmlPullParser(bytes)
            val points = ArrayList<RawNavPoint>()
            var depth = -1
            var title = ""
            var label: StringBuilder? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (localName(parser.name)) {
                        "navPoint" -> {
                            depth++
                            title = ""
                        }

                        "navLabel" -> {
                            label = StringBuilder()
                        }

                        "content" -> {
                            parser.getAttributeValue(null, "src")?.let { src ->
                                // The label came before the content, so the point takes the title the label gave.
                                points += RawNavPoint(title, src, depth.coerceAtLeast(0))
                            }
                        }
                    }

                    XmlPullParser.TEXT -> label?.append(parser.text)

                    XmlPullParser.END_TAG -> when (localName(parser.name)) {
                        "navLabel" -> {
                            label?.let { title = normaliseTitle(it.toString()) }
                            label = null
                        }

                        "navPoint" -> {
                            depth--
                        }
                    }
                }
                event = parser.next()
            }
            return points
        }

        private fun normaliseTitle(text: String): String = text.replace(WHITESPACE, " ").trim()

        /** An entry of the manifest: where its file is named (relative to the package), and its properties. */
        private class ManifestItem(val href: String, val properties: String)

        /** A contents entry as the document names it: its href is relative to the navigation document. */
        private class RawNavPoint(val title: String, val href: String, val depth: Int)

        private val WHITESPACE = Regex("""\s+""")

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

/** The largest entry read whole. A chapter or picture past this is not one a reader shows, and reading it would exhaust the heap. */
private const val MAX_ENTRY_BYTES = 32 * 1024 * 1024

/**
 * The bytes of [entry], or null when it is larger than [MAX_ENTRY_BYTES]. The archive's own size is not trusted (it can be
 * missing, or understate a compressed entry), so the bytes are counted as they are read.
 */
private fun ZipFile.readEntry(entry: ZipEntry): ByteArray? {
    if (entry.size > MAX_ENTRY_BYTES) return null
    return getInputStream(entry).use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_ENTRY_BYTES) return null
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    }
}

private const val BUFFER_BYTES = 8192

/** The value of the first attribute whose local name (the part after any prefix) is [local], or null when there is none. */
private fun XmlPullParser.attributeNamed(local: String): String? {
    for (index in 0 until attributeCount) {
        if (localName(getAttributeName(index)) == local) return getAttributeValue(index)
    }
    return null
}

/**
 * [text] with its percent-escapes decoded. The escapes are the bytes of a UTF-8 name, so a letter outside ASCII is two or
 * more of them, and a run is decoded together (`%C3%B6` is one letter, not two). A run that is not valid UTF-8 keeps the
 * one-byte-per-char reading.
 */
private fun unescape(text: String): String = PERCENT_RUN.replaceEach(text) { match ->
    val bytes = ByteArray(match.value.length / 3) { index ->
        match.value.substring(index * 3 + 1, index * 3 + 3).toInt(16).toByte()
    }
    runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        .getOrElse { String(bytes, Charsets.ISO_8859_1) }
}

private val PERCENT_RUN = Regex("""(?:%[0-9A-Fa-f]{2})+""")
