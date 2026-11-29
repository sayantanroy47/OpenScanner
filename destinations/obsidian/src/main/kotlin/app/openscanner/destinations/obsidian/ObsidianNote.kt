// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.core.model.replaceEach
import kotlin.time.Instant

/**
 * The Markdown an Obsidian or Logseq vault reads (FR-SND-015): the note with its frontmatter, the file's embed, and the text.
 *
 * Pure functions, so the frontmatter's escaping, the tags and the file names are tested on the host. The frontmatter is YAML, and
 * every string in it is written as a double-quoted YAML string, so a title with a colon, a quote or a line break cannot change the
 * structure of the note. Logseq reads the same YAML frontmatter as page properties; nothing here is specific to Obsidian.
 */
internal object ObsidianNote {
    /** The folder under the vault that holds OpenScanner's notes when a send names no subfolder. */
    const val DEFAULT_FOLDER = "OpenScanner"

    /** The folder, beside each note's folder, that holds the files the notes embed. */
    const val ATTACHMENTS = "attachments"

    /** The `source` the frontmatter names, so a note can be found by what made it. */
    const val SOURCE = "OpenScanner"

    private const val MAX_NAME_CHARS = 120

    /** The longest a file extension can be for [sanitize] to keep it whole when it cuts a long name. */
    private const val MAX_EXTENSION_CHARS = 10

    /** The characters that open a Markdown block when they start a line: a heading, a list, a quote, a table row or a rule. */
    private const val LEADING_MARKERS = "#-+*>|"

    /** A number and a dot or a parenthesis at the start of a line: Markdown reads it as an ordered list item. */
    private val ORDERED_MARKER = Regex("""^\d+[.)](?=\s|\z)""")

    /** Characters a file name may not carry on the platforms a vault is synced to, and the ones that break `[[links]]` and `#tags`. */
    private const val UNSAFE = "*\"\\/<>:|?#^[]"

    /** The note's title: the document's title, or the file's name without its extension when there is no title. */
    fun titleOf(documentTitle: String?, displayName: String): String {
        val fromDocument = documentTitle?.trim().orEmpty()
        if (fromDocument.isNotEmpty()) return fromDocument
        return displayName.substringBeforeLast('.', displayName).trim().ifEmpty { "Scan" }
    }

    /** A file name safe on the vault's platforms. An extension is kept, because the file's type is in it. */
    fun sanitize(name: String): String {
        val cleaned = buildString {
            for (c in name) append(if (c in UNSAFE || c.isISOControl()) '-' else c)
        }
        val trimmed = cleaned.trim { it == ' ' || it == '.' }
        // The extension is kept whole when a long name is cut: the file's type is in it, and Obsidian and Logseq show the file by it.
        val dot = trimmed.lastIndexOf('.')
        val extension = if (dot > 0 && trimmed.length - dot <= MAX_EXTENSION_CHARS) trimmed.substring(dot) else ""
        val stem = trimmed.substring(0, trimmed.length - extension.length)
        val cut = stem.take(MAX_NAME_CHARS - extension.length).trim { it == ' ' || it == '.' }
        return (cut + extension).ifEmpty { "Scan" }
    }

    /** The note's file name: its title, sanitised, with `.md`. */
    fun noteFileName(title: String): String = sanitize(title) + ".md"

    /** The embed that shows the attachment in the note. */
    fun embed(attachment: String): String = "![[$ATTACHMENTS/$attachment]]"

    /** A YAML double-quoted string: quotes, backslashes and control characters escaped, so the value is exactly what was given. */
    fun yamlString(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c.code < 0x20 || c.code == 0x7f -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }

    /**
     * A tag as Obsidian takes it: no leading `#`, no spaces (a space ends a tag), and no characters that end one. Empty and repeated
     * tags are dropped, in the order given.
     */
    fun tagsOf(names: List<String>): List<String> = names
        .map { name ->
            name.trim().removePrefix("#").map { c -> if (c.isLetterOrDigit() || c == '_' || c == '-' || c == '/') c else '-' }
                .joinToString("")
                .trim('-', '/')
        }
        .filter(String::isNotEmpty)
        .distinct()

    /**
     * The whole note: frontmatter (title, created, type, pages, tags, source, id), the embed of the file, and the recognised text.
     * The same inputs always give the same text, which is what lets a retry recognise its own note.
     */
    fun render(
        title: String,
        createdAt: Instant,
        docType: String,
        pages: Int,
        tags: List<String>,
        id: String,
        attachment: String,
        text: String,
    ): String = buildString {
        append("---\n")
        append("title: ").append(yamlString(title)).append('\n')
        append("created: ").append(createdAt.toString()).append('\n')
        append("type: ").append(yamlString(docType)).append('\n')
        append("pages: ").append(pages).append('\n')
        if (tags.isEmpty()) {
            append("tags: []\n")
        } else {
            append("tags:\n")
            for (tag in tags) append("  - ").append(yamlString(tag)).append('\n')
        }
        append("source: ").append(SOURCE).append('\n')
        append("id: ").append(yamlString(id)).append('\n')
        append("---\n\n")
        append(embed(attachment)).append('\n')
        if (text.isNotBlank()) append('\n').append(text.trim().lines().joinToString("\n") { escapeLine(it) }).append('\n')
    }

    /**
     * A line of recognised text with the Markdown that Obsidian would read as structure escaped, so the words show as they were written
     * (A10b-012): a leading heading, list, quote, table or rule marker, a fence, an ordered-list number, and a `[[` link.
     */
    fun escapeLine(line: String): String {
        val indent = line.takeWhile { it == ' ' || it == '\t' }
        val rest = line.substring(indent.length)
        val fence = rest.takeWhile { it == '`' || it == '~' }
        val escaped = when {
            fence.length >= 3 -> fence.map { "\\$it" }.joinToString("") + rest.substring(fence.length)
            rest.isNotEmpty() && rest[0] in LEADING_MARKERS -> "\\" + rest
            ORDERED_MARKER.containsMatchIn(rest) -> ORDERED_MARKER.replaceEach(rest) { m -> m.value.dropLast(1) + "\\" + m.value.last() }
            else -> rest
        }
        return indent + escaped.replace("[[", "\\[\\[")
    }

    /** The path of a note or file relative to the vault: the folder segments, then the name. */
    fun relativePath(segments: List<String>, name: String): String = (segments + name).joinToString("/")

    /** Folder segments of a send's subfolder, each sanitised, or the default folder when none is named. */
    fun folderSegments(subfolder: String?): List<String> {
        val named = subfolder.orEmpty().split('/').map(String::trim).filter(String::isNotEmpty).map(::sanitize)
        return named.ifEmpty { listOf(DEFAULT_FOLDER) }
    }
}
