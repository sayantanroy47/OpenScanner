// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import org.xmlpull.v1.XmlPullParser

/** One block of a FictionBook body: a heading, a paragraph, or a picture named by its binary id. */
sealed interface Fb2Block {
    data class Heading(val text: String, val level: Int) : Fb2Block

    data class Paragraph(val text: String) : Fb2Block

    data class Picture(val id: String) : Fb2Block
}

/** A FictionBook (FB2) document: its title, its body in reading order, and the pictures stored inside it. */
class Fb2Book(
    val title: String?,
    val blocks: List<Fb2Block>,
    /** The decoded binaries by id; a picture is `#id` in the body. */
    val pictures: Map<String, ByteArray>,
)

/**
 * FictionBook 2 (FR-CNV-011): the XML that FB2 files are, read for the body's titles, paragraphs and pictures in order.
 *
 * The description (metadata, annotation, cover information) is not part of the text, except for the book's title. Pictures are
 * base64 `binary` elements at the end of the file, and they are decoded here so the layout can place them. Inline markup such as
 * emphasis is flattened to its text: an FB2 reader's emphasis is a style, and this layout sets a body in one style.
 */
object Fb2 {
    fun parse(bytes: ByteArray): Fb2Book {
        val parser = xmlPullParser(bytes)
        val blocks = ArrayList<Fb2Block>()
        val pictures = HashMap<String, ByteArray>()
        var title: String? = null
        var inDescription = false
        var inBookTitle = false
        val bookTitle = StringBuilder()
        var sectionDepth = 0
        var block: StringBuilder? = null
        var blockName: String? = null
        // Pictures met inside a paragraph or heading, placed after it: a picture is never dropped for sitting in a line of text.
        val inlinePictures = ArrayList<String>()
        var binaryId: String? = null
        val binaryText = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = localName(parser.name)
                    when {
                        name == "description" -> {
                            inDescription = true
                        }

                        inDescription -> {
                            if (name == "book-title") {
                                inBookTitle = true
                                bookTitle.setLength(0)
                            }
                        }

                        name == "binary" -> {
                            binaryId = parser.getAttributeValue(null, "id")
                            binaryText.setLength(0)
                        }

                        name == "section" -> {
                            sectionDepth++
                        }

                        name == "image" -> {
                            val id = hrefOf(parser)
                            if (id != null) {
                                if (block == null) blocks.add(Fb2Block.Picture(id)) else inlinePictures.add(id)
                            }
                        }

                        block == null && name in BLOCKS -> {
                            block = StringBuilder()
                            blockName = name
                        }
                    }
                }

                XmlPullParser.TEXT -> {
                    val text = parser.text ?: ""
                    when {
                        binaryId != null -> binaryText.append(text)
                        inBookTitle -> bookTitle.append(text)
                        block != null -> block.append(text)
                    }
                }

                XmlPullParser.END_TAG -> {
                    val name = localName(parser.name)
                    when {
                        name == "binary" -> {
                            val id = binaryId
                            if (id != null) decodeBase64(binaryText.toString())?.let { pictures[id] = it }
                            binaryId = null
                        }

                        name == "description" -> {
                            inDescription = false
                        }

                        name == "book-title" -> {
                            inBookTitle = false
                            if (title == null) title = normalize(bookTitle.toString()).ifEmpty { null }
                        }

                        name == "section" -> {
                            sectionDepth--
                        }

                        block != null && name == blockName -> {
                            val text = normalize(block.toString())
                            if (text.isNotEmpty()) {
                                blocks += if (name == "title" || name == "subtitle") {
                                    Fb2Block.Heading(text, level = sectionDepth.coerceIn(1, MAX_HEADING_LEVEL))
                                } else {
                                    Fb2Block.Paragraph(text)
                                }
                            }
                            inlinePictures.forEach { blocks += Fb2Block.Picture(it) }
                            inlinePictures.clear()
                            block = null
                            blockName = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return Fb2Book(title, blocks, pictures)
    }

    /** The FictionBook as styled text. A picture is placed where the body puts it, sized to fit [maxWidthPt] by [maxHeightPt]. */
    fun toSpans(book: Fb2Book, maxWidthPt: Int, maxHeightPt: Int): Spanned = build(book, maxWidthPt, maxHeightPt).first

    /**
     * The FictionBook as styled text, with an outline entry for each heading (FR-CNV-011): a section's title starts the section, and its
     * depth is the section's level below the top, so a section inside a section is one level further down.
     */
    fun toFlow(book: Fb2Book, maxWidthPt: Int, maxHeightPt: Int): FlowContent {
        val (text, marks) = build(book, maxWidthPt, maxHeightPt)
        return FlowContent(text, marks)
    }

    private fun build(book: Fb2Book, maxWidthPt: Int, maxHeightPt: Int): Pair<Spanned, List<FlowMark>> {
        val out = SpannableStringBuilder()
        val marks = ArrayList<FlowMark>()
        for (block in book.blocks) {
            when (block) {
                is Fb2Block.Heading -> {
                    val start = out.length
                    marks += FlowMark(block.text, offset = start, depth = block.level - 1)
                    out.append(block.text)
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, FLAGS)
                    out.setSpan(RelativeSizeSpan(HEADING_SCALE - (block.level - 1) * HEADING_STEP), start, out.length, FLAGS)
                    out.append("\n\n")
                }

                is Fb2Block.Paragraph -> {
                    out.append(block.text).append("\n\n")
                }

                is Fb2Block.Picture -> {
                    val picture = book.pictures[block.id]?.let { decodePicture(it, maxWidthPt, maxHeightPt) }
                    if (picture == null) {
                        out.append("[image]\n\n")
                    } else {
                        val start = out.length
                        out.append(OBJECT_REPLACEMENT)
                        out.setSpan(ImageSpan(picture), start, out.length, FLAGS)
                        out.append("\n\n")
                    }
                }
            }
        }
        return out to marks
    }

    private fun hrefOf(parser: XmlPullParser): String? {
        for (index in 0 until parser.attributeCount) {
            if (parser.getAttributeName(index).substringAfter(':') == "href") {
                return parser.getAttributeValue(index).removePrefix("#")
            }
        }
        return null
    }

    private fun decodeBase64(text: String): ByteArray? =
        runCatching { java.util.Base64.getMimeDecoder().decode(text.trim()) }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun normalize(text: String): String = text.replace(WHITESPACE, " ").trim()

    private val BLOCKS = setOf("title", "subtitle", "p", "v", "text-author")
    private val WHITESPACE = Regex("""\s+""")
    private const val MAX_HEADING_LEVEL = 3
    private const val FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private const val HEADING_SCALE = 1.5f
    private const val HEADING_STEP = 0.15f
    private const val OBJECT_REPLACEMENT = "￼"
}
