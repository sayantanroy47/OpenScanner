// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock

/** A run of text with its emphasis, as the writers put it into a paragraph. */
internal data class TextRun(val text: String, val bold: Boolean)

/** A list item's marker read off its text: ordered (a number or a letter) or a bullet, and the text after the marker. */
internal class ListMarker(val ordered: Boolean, val text: String)

/**
 * What every writer shares: list markers, runs of text, the level limits each format keeps to, and the names of figure pictures.
 *
 * The layout analyser keeps a list marker in the text of its item, so a writer reads the marker off the text and says it as a
 * list, rather than writing the bullet twice.
 */
internal object OfficeText {
    /** The same marker rule the layout analyser uses to start a list item (`•`, `-`, `1.`, `(a)`). */
    private val ITEM = Regex(
        """^\s*([•●◦▪■‣⁃\-–—*]|\(?\d{1,3}[.)]|\(?[a-zA-Z][.)])\s+(.*)$""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Heading levels the formats keep to: 1, 2 and 3. A level the analyser gave above or below is brought into range. */
    const val MAX_HEADING_LEVEL = 3

    /** List nesting the formats keep to. */
    const val MAX_LIST_LEVEL = 8

    /** The marker and the text of a list item, or null when [text] starts no item. */
    fun listMarker(text: String): ListMarker? {
        val match = ITEM.find(text) ?: return null
        val marker = match.groupValues[1]
        return ListMarker(ordered = marker.any { it.isLetterOrDigit() }, text = match.groupValues[2])
    }

    /**
     * The runs of a block's text: one run per line, a space between two lines, and each run bold when its line is. A list
     * item's marker is taken off its first line, because the list itself says it.
     */
    fun runs(block: LayoutBlock): List<TextRun> {
        val runs = ArrayList<TextRun>()
        block.lines.forEachIndexed { index, line ->
            if (index > 0) runs += TextRun(" ", false)
            var text = line.text
            if (index == 0 && block.kind == BlockKind.LIST_ITEM) text = listMarker(text)?.text ?: text
            runs += TextRun(text, line.bold)
        }
        return runs
    }

    /** The text of a block with its lines joined by a space, a list marker left in place. */
    fun plainText(block: LayoutBlock): String = block.lines.joinToString(" ") { it.text.trim() }.trim()

    /** Whether a list block is ordered, by its first item's marker. A list with no readable marker is a bullet list. */
    fun isOrdered(block: LayoutBlock): Boolean = listMarker(block.lines.firstOrNull()?.text.orEmpty())?.ordered ?: false

    /** A heading level in range: at least 1 and at most [MAX_HEADING_LEVEL]. */
    fun headingLevel(level: Int): Int = level.coerceIn(1, MAX_HEADING_LEVEL)

    /** A list nesting in range, counted from 0. */
    fun listLevel(level: Int): Int = level.coerceIn(0, MAX_LIST_LEVEL)

    /**
     * The file name of a figure's picture, from its page and its block, both counted from 1. [slug] is put in front when the
     * picture is written next to other files (Markdown), so two exports in one folder never share a name.
     */
    fun pictureName(pageNumber: Int, blockNumber: Int, slug: String = ""): String {
        val stem = "figure-p$pageNumber-$blockNumber.png"
        return if (slug.isEmpty()) stem else "$slug-$stem"
    }

    /**
     * A name made safe for a file: letters and digits kept, everything else a hyphen, the hyphens folded, and never empty. Used
     * where a title becomes part of a file name.
     */
    fun slug(title: String): String {
        val folded = title.map { if (it.isLetterOrDigit()) it else '-' }.joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
        return folded.take(MAX_SLUG).ifEmpty { "document" }
    }

    /**
     * A size fitted inside a box, keeping its shape: the same width and height when they already fit, otherwise scaled down by the
     * larger excess. Sizes are in one unit, any unit.
     */
    fun fit(width: Float, height: Float, maxWidth: Float, maxHeight: Float): Pair<Float, Float> {
        val scale = minOf(1f, maxWidth / width, maxHeight / height)
        return width * scale to height * scale
    }

    /** A cell or a single line of text: line breaks become spaces, so a cell never breaks a row apart. */
    fun singleLine(text: String): String = text.replace(Regex("\\s*[\\r\\n]+\\s*"), " ").trim()

    private const val MAX_SLUG = 60
}
