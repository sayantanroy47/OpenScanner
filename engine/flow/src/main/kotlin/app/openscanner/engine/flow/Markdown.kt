// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.LeadingMarginSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan

/**
 * Markdown, in the basics of CommonMark (FR-CNV-011), turned into styled text for [HtmlFlow]-free layout.
 *
 * Block level: ATX headings (`#` to `######`), paragraphs, fenced code (``` or ~~~), block quotes, bullet and numbered lists, and
 * horizontal rules. Inline level: `*emphasis*` and `_emphasis_`, `**strong**` and `__strong__`, `` `code` ``, `[links](url)`, pictures
 * `![alt](src)` and backslash escapes. Each construct is a span over the text, so the layout measures and wraps it like any other text.
 *
 * What it does not do, on purpose: setext headings, nested lists and block quotes, reference-style links, and raw HTML, which is read
 * as text. Those are the parts of CommonMark that matter least for a document that becomes a PDF, and each one left out is a rule that
 * a test can name.
 */
object Markdown {
    /** The Markdown in [source] as styled text. A picture is shown when [pictures] knows its `src`, and its alt text otherwise. */
    fun toSpans(source: String, pictures: PictureLookup = PictureLookup.NONE): Spanned {
        val out = SpannableStringBuilder()
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val paragraph = ArrayList<String>()
        // A list item is emitted only once its text is complete, so the lines that wrap onto the next line stay in it.
        var openItem: OpenItem? = null

        fun flushItem() {
            val open = openItem ?: return
            emitItem(out, open.indentChars, open.marker, open.text, pictures)
            openItem = null
        }

        fun flushParagraph() {
            flushItem()
            if (paragraph.isEmpty()) return
            emitParagraph(out, paragraph.joinToString(" "), pictures)
            paragraph.clear()
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            val fence = FENCE.matchEntire(trimmed)
            val heading = HEADING.matchEntire(trimmed)
            val item = ITEM.matchEntire(line)
            when {
                trimmed.isEmpty() -> {
                    flushParagraph()
                    index++
                }

                fence != null -> {
                    flushParagraph()
                    val marker = trimmed.takeWhile { it == trimmed[0] }
                    index++
                    val code = ArrayList<String>()
                    while (index < lines.size && !isClosingFence(lines[index], marker)) {
                        code += lines[index]
                        index++
                    }
                    index++
                    emitCode(out, code.joinToString("\n"))
                }

                heading != null -> {
                    flushParagraph()
                    emitHeading(out, heading.groupValues[1].length, heading.groupValues[2], pictures)
                    index++
                }

                RULE.matches(trimmed) -> {
                    flushParagraph()
                    out.append(RULE_TEXT).append("\n\n")
                    index++
                }

                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val quoted = ArrayList<String>()
                    while (index < lines.size && lines[index].trimStart().startsWith(">")) {
                        quoted += lines[index].trimStart().removePrefix(">").trim()
                        index++
                    }
                    emitQuote(out, quoted.filter { it.isNotEmpty() }.joinToString(" "), pictures)
                }

                item != null -> {
                    flushParagraph()
                    openItem = OpenItem(item.groupValues[1].length, item.groupValues[2], item.groupValues[3])
                    index++
                }

                else -> {
                    // A line right after a list item, with no blank line between, is the rest of that item's text.
                    val open = openItem
                    if (open != null) {
                        open.text = if (open.text.isEmpty()) trimmed else "${open.text} $trimmed"
                    } else {
                        paragraph += trimmed
                    }
                    index++
                }
            }
        }
        flushParagraph()
        return trimmedEnd(out)
    }

    private fun emitParagraph(out: SpannableStringBuilder, text: String, pictures: PictureLookup) {
        appendInline(out, text, pictures, Style())
        out.append("\n\n")
    }

    private fun emitHeading(out: SpannableStringBuilder, level: Int, text: String, pictures: PictureLookup) {
        val start = out.length
        appendInline(out, text, pictures, Style(bold = true))
        out.setSpan(RelativeSizeSpan(HEADING_SCALE[(level - 1).coerceIn(0, HEADING_SCALE.size - 1)]), start, out.length, FLAGS)
        out.append("\n\n")
    }

    private fun emitCode(out: SpannableStringBuilder, code: String) {
        val start = out.length
        out.append(code)
        out.setSpan(TypefaceSpan(MONOSPACE), start, out.length, FLAGS)
        out.append("\n\n")
    }

    private fun emitQuote(out: SpannableStringBuilder, text: String, pictures: PictureLookup) {
        val start = out.length
        appendInline(out, text, pictures, Style(italic = true))
        out.setSpan(QuoteSpan(), start, out.length, FLAGS)
        out.append("\n\n")
    }

    private fun emitItem(out: SpannableStringBuilder, indentChars: Int, marker: String, text: String, pictures: PictureLookup) {
        val level = indentChars / 2
        val start = out.length
        val number = marker.trimEnd('.', ')').toIntOrNull()
        out.append(if (number == null) BULLET else "$number.").append(NO_BREAK_SPACE)
        appendInline(out, text, pictures, Style())
        val margin = LIST_INDENT_PX * (level + 1)
        out.setSpan(LeadingMarginSpan.Standard(margin, margin + HANGING_PX), start, out.length, FLAGS)
        out.append("\n")
    }

    /** A list item read so far: its indent, its marker and the text it has, which may run on over the lines that follow. */
    private class OpenItem(val indentChars: Int, val marker: String, var text: String)

    /** The formatting that applies to the text being appended. */
    private data class Style(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val monospace: Boolean = false,
    )

    private enum class Kind { ESCAPE, CODE, IMAGE, LINK, STRONG, EMPHASIS }

    private class Match(val range: IntRange, val kind: Kind, val groups: List<String>)

    /** The inline constructs, in the order they win a tie: a construct that starts at the same place as another takes precedence. */
    private val inline: List<Pair<Kind, Regex>> = listOf(
        Kind.ESCAPE to Regex("""\\([\\`*_{}\[\]()#+\-.!>|~])"""),
        Kind.CODE to Regex("""`([^`]+)`"""),
        Kind.IMAGE to Regex("""!\[([^\]]*)]\(([^)\s]+)(?:\s+"[^"]*")?\)"""),
        Kind.LINK to Regex("""\[([^\]]+)]\(([^)\s]+)(?:\s+"[^"]*")?\)"""),
        Kind.STRONG to Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*"""),
        Kind.STRONG to Regex("""(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])"""),
        Kind.EMPHASIS to Regex("""\*(?=\S)(.+?)(?<=\S)\*"""),
        Kind.EMPHASIS to Regex("""(?<![\p{L}\p{N}_])_(?=\S)(.+?)(?<=\S)_(?![\p{L}\p{N}_])"""),
    )

    /** A closing fence is the same marker and nothing else after it (CommonMark), so `` ```python `` does not close a block. */
    private fun isClosingFence(line: String, marker: String): Boolean {
        val trimmed = line.trim()
        return trimmed.length >= marker.length && trimmed.all { it == marker[0] }
    }

    /**
     * The first construct at or after [from]. Each pattern's next match is kept in [next] and reused while the scan has not
     * passed it, and a pattern with no further match is recorded in [exhausted] and never searched again. Without this a
     * pattern was searched from the current position for every construct on the line.
     */
    private fun nextMatch(text: String, from: Int, next: Array<MatchResult?>, exhausted: BooleanArray): Match? {
        var best: Match? = null
        for (index in inline.indices) {
            val (kind, pattern) = inline[index]
            val cached = next[index]
            if (!exhausted[index] && (cached == null || cached.range.first < from)) {
                val found = pattern.find(text, from)
                next[index] = found
                if (found == null) exhausted[index] = true
            }
            val found = next[index] ?: continue
            if (best == null || found.range.first < best.range.first) {
                best = Match(found.range, kind, found.groupValues.drop(1))
            }
        }
        return best
    }

    private fun appendInline(out: SpannableStringBuilder, text: String, pictures: PictureLookup, style: Style) {
        val next = arrayOfNulls<MatchResult>(inline.size)
        val exhausted = BooleanArray(inline.size)
        var position = 0
        while (position < text.length) {
            val match = nextMatch(text, position, next, exhausted) ?: break
            appendRun(out, text.substring(position, match.range.first), style)
            when (match.kind) {
                Kind.ESCAPE -> {
                    appendRun(out, match.groups[0], style)
                }

                Kind.CODE -> {
                    appendRun(out, match.groups[0], style.copy(monospace = true))
                }

                Kind.IMAGE -> {
                    appendImage(out, alt = match.groups[0], src = match.groups[1], pictures, style)
                }

                Kind.LINK -> {
                    val start = out.length
                    appendInline(out, match.groups[0], pictures, style)
                    out.setSpan(URLSpan(match.groups[1]), start, out.length, FLAGS)
                }

                Kind.STRONG -> {
                    appendInline(out, match.groups[0], pictures, style.copy(bold = true))
                }

                Kind.EMPHASIS -> {
                    appendInline(out, match.groups[0], pictures, style.copy(italic = true))
                }
            }
            position = match.range.last + 1
        }
        appendRun(out, text.substring(position), style)
    }

    private fun appendRun(out: SpannableStringBuilder, text: String, style: Style) {
        if (text.isEmpty()) return
        val start = out.length
        out.append(text)
        if (style.bold) out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, FLAGS)
        if (style.italic) out.setSpan(StyleSpan(Typeface.ITALIC), start, out.length, FLAGS)
        if (style.monospace) out.setSpan(TypefaceSpan(MONOSPACE), start, out.length, FLAGS)
    }

    private fun appendImage(out: SpannableStringBuilder, alt: String, src: String, pictures: PictureLookup, style: Style) {
        val picture = pictures.picture(src)
        if (picture == null) {
            appendRun(out, "[${alt.ifEmpty { "image" }}]", style)
            return
        }
        val start = out.length
        out.append(OBJECT_REPLACEMENT)
        out.setSpan(ImageSpan(picture), start, out.length, FLAGS)
    }

    private fun trimmedEnd(out: SpannableStringBuilder): Spanned {
        while (out.isNotEmpty() && out[out.length - 1].isWhitespace()) out.delete(out.length - 1, out.length)
        return out
    }

    private const val FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private const val MONOSPACE = "monospace"
    private const val BULLET = "•"
    private const val NO_BREAK_SPACE = " "
    private const val OBJECT_REPLACEMENT = "￼"
    private const val RULE_TEXT = "———"
    private const val LIST_INDENT_PX = 16
    private const val HANGING_PX = 14

    /** Heading sizes, from `#` (largest) to `######`. */
    private val HEADING_SCALE = floatArrayOf(1.6f, 1.4f, 1.2f, 1.05f, 1f, 1f)

    /**
     * A fence opens a code block. A backtick fence's info string may not contain a backtick (CommonMark), so a line such as
     * ```` ```code``` prose ```` is text and does not open a block that runs to the end of the document.
     */
    private val FENCE = Regex("""(?:`{3,}[^`]*|~{3,}.*)""")
    /** A closing run of `#` counts only after a space, so `# C#` is the heading `C#` (CommonMark). */
    private val HEADING = Regex("""(#{1,6})\s+(.+?)(?:\s+#+)?\s*""")
    private val RULE = Regex("""(\*\s*){3,}|(-\s*){3,}|(_\s*){3,}""")
    private val ITEM = Regex("""(\s*)([-*+]|\d{1,9}[.)])\s+(.*)""")
}

/** The link target of a [URLSpan], for a test that reads the spans back. */
internal fun linkTargets(text: Spanned): List<String> = text.getSpans(0, text.length, URLSpan::class.java).map { it.url }
