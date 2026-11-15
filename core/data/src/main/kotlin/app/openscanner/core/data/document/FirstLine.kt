// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentTypeCountRow
import app.openscanner.core.database.PageOcrTextRow
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.TextTrust

/**
 * The longest first line kept, in characters (Milestone R, R.5): long enough to recognise a document by, short enough for one
 * line under a title on the library's card.
 */
internal const val FIRST_LINE_CHARS = 48

/** How many documents the library's backfill reads the text of in one go, so opening a large library never stalls on it. */
internal const val FIRST_LINE_BATCH = 200

private val WHITESPACE = Regex("\\s+")

/** Three letters in a row: less than that is an OCR fragment ("I", "|:"), not a line anyone would recognise a page by. */
private val LETTER_RUN = Regex("\\p{L}{3}")

/**
 * The lowest mean recognition confidence (0 to 1) a page may have and still give the library's subtitle. It is the engine's own
 * "unsure" line (`PageGrading`, `UNSURE`): a page whose words are on average that unsure is read as a guess, and its text is not shown
 * under a title. A page with no recognition record (a PDF's text layer) is not a guess and is not gated.
 */
internal const val FIRST_LINE_MIN_CONFIDENCE: Float = TextTrust.PAGE_MIN_CONFIDENCE

/**
 * The first line of a document's recognised text: the first line that is not blank, of its pages in page order, with its inner
 * spaces collapsed and trimmed to [FIRST_LINE_CHARS]. Null when no page has a line that [isTrustworthyLine] accepts. A blank line is
 * never a first line, so a page that starts with a gap still shows what is written under it. A line that fails the checks is passed
 * over the same way, so the subtitle falls back to nothing rather than to recognition junk.
 */
internal fun firstLineOf(pageTexts: List<String>): String? {
    for (text in pageTexts) {
        firstTrustworthyLineOf(text)?.let { return it }
    }
    return null
}

/**
 * The same as [firstLineOf], for rows that carry each page's recognition confidence. A page recognised below
 * [FIRST_LINE_MIN_CONFIDENCE] is passed over whole: its lines are guesses, and a later page may still give a line.
 */
internal fun firstLineOfRows(pages: List<PageOcrTextRow>): String? {
    for (page in pages) {
        val confidence = page.meanConfidence
        if (confidence != null && confidence < FIRST_LINE_MIN_CONFIDENCE) continue
        firstTrustworthyLineOf(page.text)?.let { return it }
    }
    return null
}

private fun firstTrustworthyLineOf(text: String): String? {
    for (raw in text.lineSequence()) {
        val line = raw.trim().replace(WHITESPACE, " ")
        if (line.isNotEmpty() && isTrustworthyLine(line)) return takeWholeCharacters(line, FIRST_LINE_CHARS)
    }
    return null
}

/**
 * The first [count] UTF-16 units of [text], without ending inside a surrogate pair: a character outside the Basic Multilingual Plane
 * (an emoji, a rare Han character) cut in half draws as a box on the card.
 */
internal fun takeWholeCharacters(text: String, count: Int): String {
    if (text.length <= count) return text
    val end = if (Character.isHighSurrogate(text[count - 1])) count - 1 else count
    return text.substring(0, end)
}

/**
 * Whether a line of recognised text is fit to be a document's subtitle. Each check rejects a pattern that OCR produces when it reads
 * a page it cannot read, and none of them is a dictionary, so none rejects a real line for a word it does not know:
 *
 * - three letters in a row (a fragment such as "I" or "|:" is not a line);
 * - no inverted question or exclamation mark: a page read upside down or from a skewed scan produces "¿" and "¡" where a letter should
 *   be ("¿snonuquco pasand o ..."), and no title starts with one;
 * - at least 60 per cent of the line's visible characters are letters or digits (a line of punctuation and marks is not text);
 * - no word mixes letters of two scripts ("Tenancy аgreement" with a Cyrillic "а"): a word of one language is one script. Han, kana and
 *   Hangul count as one script, as they are written together in Japanese and Korean.
 *
 * A line of plausible letters that the recogniser was not sure of ("tha Kaa Amaha fuion", "JOSIADE") passes these checks on its shape
 * alone; those are rejected by the page's recognition confidence in [firstLineOfRows], because a word's shape cannot tell "JOSIADE" from
 * "PASSPORT".
 */
internal fun isTrustworthyLine(line: String): Boolean {
    if (!LETTER_RUN.containsMatchIn(line)) return false
    if (line.any { it == '¿' || it == '¡' }) return false
    val visible = line.count { !it.isWhitespace() }
    val letterOrDigit = line.count { !it.isWhitespace() && (it.isLetter() || it.isDigit()) }
    if (letterOrDigit * 5 < visible * 3) return false
    return line.split(' ').none { word -> mixesScripts(word) }
}

/** True when the letters of [word] come from more than one writing system. */
private fun mixesScripts(word: String): Boolean {
    val scripts = HashSet<Character.UnicodeScript>()
    var index = 0
    while (index < word.length) {
        val codePoint = word.codePointAt(index)
        if (Character.isLetter(codePoint)) {
            val script = Character.UnicodeScript.of(codePoint)
            scripts += if (script in CJK_SCRIPTS) Character.UnicodeScript.HAN else script
        }
        index += Character.charCount(codePoint)
    }
    return scripts.size > 1
}

private val CJK_SCRIPTS = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
    Character.UnicodeScript.BOPOMOFO,
)

/** How many pages' text [firstLineOfDocument] reads at a time. */
private const val FIRST_LINE_CHUNK = 4

/**
 * The first line of a document's recognised text, as [firstLineOf] works it out, read a few pages at a time from the front and
 * stopping at the first page that has one. Saving one page's text then costs a read of the first pages, not of the whole document,
 * which made the OCR of a long document quadratic.
 */
internal suspend fun firstLineOfDocument(documents: DocumentDao, documentId: String): String? {
    var offset = 0
    while (true) {
        val chunk = documents.pageTextsFrom(documentId, FIRST_LINE_CHUNK, offset)
        firstLineOfRows(chunk)?.let { return it }
        if (chunk.size < FIRST_LINE_CHUNK) return null
        offset += FIRST_LINE_CHUNK
    }
}

/**
 * The live documents of each type, from the rows the database counts (Milestone R, R.5): a stored id the type list does not know is
 * counted as [DocumentType.UNKNOWN], as the document itself is, and two rows of one type are added together.
 */
internal fun typeCountsOf(rows: List<DocumentTypeCountRow>): Map<DocumentType, Int> =
    rows.groupBy { DocumentType.fromId(it.docType) }.mapValues { (_, same) -> same.sumOf { it.count } }
