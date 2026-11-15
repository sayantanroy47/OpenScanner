// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import app.openscanner.core.model.CsvCell
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One document as the open-format export writes it: the same object in `document.json`, as an element of `library.json`, and as
 * a row of `library.csv` (FR-LIB-019). Every field is a plain value a reader without the app can use.
 *
 * @param created and [updated] are ISO-8601 instants, in UTC.
 * @param folder the folders the document sits in, from the top down and joined with `/`, or null at the top level.
 * @param color the label colour's name, or null.
 * @param kind `scan` for a document made from pages, `pdf` for a PDF kept as it was.
 * @param documentType the document's type's id (`receipt`, `unknown`, ...), as the app stores it.
 * @param fields the values read from the text (`date`, `issuer`, `title`), keyed by name; empty when none were read.
 * @param ocr the text of each page that has any, in page order. The page numbers are one-based.
 */
@Serializable
data class LibraryRecord(
    val id: String,
    val title: String,
    val created: String,
    val updated: String,
    val folder: String? = null,
    val tags: List<String> = emptyList(),
    val color: String? = null,
    val pinned: Boolean = false,
    val kind: String,
    val pages: Int,
    val documentType: String,
    val fields: Map<String, String> = emptyMap(),
    val ocr: List<OcrPageText> = emptyList(),
)

/** The text of one page, as the export writes it. */
@Serializable
data class OcrPageText(
    val page: Int,
    val text: String,
)

/** What an export made, and what it could not write, by name. */
data class LibraryExportOutcome(
    val documents: Int,
    val skipped: Int,
    val names: List<String>,
)

/** The JSON the export writes. Pretty-printed in a document's own file, one line per document in `library.json`. */
object LibraryJson {
    private val pretty = Json {
        prettyPrint = true
        encodeDefaults = true
    }
    private val compact = Json {
        encodeDefaults = true
    }

    /** A document's `document.json`. */
    fun document(record: LibraryRecord): String = pretty.encodeToString(LibraryRecord.serializer(), record)

    /** One document as an element of `library.json`, without line breaks. */
    fun element(record: LibraryRecord): String = compact.encodeToString(LibraryRecord.serializer(), record)

    /** The whole of `library.json` for [records]: a JSON array. */
    fun array(records: List<LibraryRecord>): String = "[" + records.joinToString(",") { element(it) } + "]"
}

/**
 * `library.csv`: one row per document, in RFC 4180 form (FR-LIB-019).
 *
 * The columns are `id,title,created,updated,folder,tags,color,pages,fields`. Tags are joined with `;`. Fields are written as
 * `key=value` pairs joined with `;`. A value that contains a comma, a double quote or a line break is wrapped in double quotes,
 * and each double quote inside it is doubled. Rows end in CRLF, as the RFC asks.
 *
 * A text cell that a spreadsheet would run as a formula (it starts with `=`, `+`, `-`, `@`, a tab or a carriage return) gets an
 * apostrophe in front, through [CsvCell]. The titles and fields come from recognised text, so this is the one place they are safe.
 */
object LibraryCsv {
    const val HEADER: String = "id,title,created,updated,folder,tags,color,pages,fields"

    fun row(record: LibraryRecord): String {
        val columns = listOf(
            record.id,
            CsvCell.safe(record.title),
            record.created,
            record.updated,
            CsvCell.safe(record.folder.orEmpty()),
            CsvCell.safe(record.tags.joinToString(";")),
            CsvCell.safe(record.color.orEmpty()),
            record.pages.toString(),
            CsvCell.safe(record.fields.entries.joinToString(";") { "${it.key}=${it.value}" }),
        )
        return columns.joinToString(",") { escape(it) } + "\r\n"
    }

    /** One value, quoted when it must be. */
    fun escape(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        return if (needsQuotes) "\"" + value.replace("\"", "\"\"") + "\"" else value
    }
}

/**
 * File and folder names the export makes from a document's title (FR-LIB-019).
 *
 * A character that no file system allows (`/ \ : * ? " < > |`) and every control character becomes `_`, so the name still reads
 * as the title. The result is trimmed of spaces and of the dots at its ends (a name that ends in a dot is refused on Windows),
 * and it is at most [MAX] characters, with the extension counted in. A name left empty takes the fallback.
 */
object SafeFileNames {
    const val MAX: Int = 120

    private val forbidden = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    /** [raw] as a name of at most [max] characters, or [fallback] when nothing is left of it. */
    fun clean(raw: String, fallback: String = "Untitled", max: Int = MAX): String {
        val replaced = raw.replace(forbidden, "_").trim().trim('.', ' ')
        val name = replaced.takeWhole(max).trim().trimEnd('.', ' ')
        return name.ifEmpty { fallback.takeWhole(max) }
    }

    /** `stem.extension`, the stem cleaned so that the whole name is at most [MAX] characters. */
    fun withExtension(stem: String, extension: String): String =
        clean(stem, max = MAX - extension.length - 1) + "." + extension

    /** [name] with a counter, as `name (n)`, for a name already taken in its folder. The counter is kept whatever the length. */
    fun withCounter(name: String, counter: Int): String {
        val suffix = " ($counter)"
        return name.takeWhole(MAX - suffix.length).trimEnd() + suffix
    }

    /**
     * The first [max] characters, never ending on half of a surrogate pair: an emoji cut across its two halves is not a name a
     * provider can store, so the export would leave that document out.
     */
    private fun String.takeWhole(max: Int): String {
        if (length <= max) return this
        val end = if (max > 0 && Character.isHighSurrogate(this[max - 1])) max - 1 else max
        return substring(0, end)
    }
}
