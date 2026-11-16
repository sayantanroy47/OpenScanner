// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

/**
 * The language a written document is tagged with, and the fonts its scripts are set in (A5b-019, A5b-020).
 *
 * The app carries no language detector (ML Kit is excluded by ADR-0003 and ADR-0009), so the language comes from what the app already
 * knows: the recogniser's language when any of the text was read by OCR, else the dominant Unicode script of the text, else the device's
 * locale. A script that names its language (Devanagari, Arabic, Han, Hangul and the rest) is mapped to it. Cyrillic is named as Russian
 * only when the text has none of the letters that mark Ukrainian, Belarusian, Serbian or Macedonian. Latin is shared by too many languages
 * to name, so a Latin text takes the device's language.
 */
object OfficeLanguage {
    /** The tag for a document whose language is not known, as ISO 639 gives it. */
    const val UNDETERMINED = OfficeDocument.UNDETERMINED_LANGUAGE

    /** The Word tag used when a document's language is not known: the default the writers used before a language was known. */
    private const val DEFAULT_WORD_TAG = "en-US"

    /** The fonts a language's scripts are set in beyond Calibri: a complex script's font and an East Asian script's, or null where Calibri does. */
    data class ScriptFonts(val complex: String?, val eastAsia: String?)

    /**
     * The language tag of a document. [ocrLanguage] is the recogniser's language (a BCP 47 tag) when any of the text came from OCR,
     * otherwise null; [text] is the document's text; [deviceTag] is the device locale's tag.
     */
    fun detect(text: String, ocrLanguage: String?, deviceTag: String): String {
        val scripted = fromScript(text)
        if (!ocrLanguage.isNullOrBlank() && ocrLanguage != UNDETERMINED) {
            // The recogniser is asked for the device's language unless the person chose another, so its tag can name English for a page
            // of Hindi. A script that names a language is what the text itself says, and it wins when the two disagree.
            return if (scripted != null && primary(scripted) != primary(ocrLanguage)) scripted else ocrLanguage
        }
        return scripted ?: deviceTag.takeIf { it.isNotBlank() && it != UNDETERMINED } ?: UNDETERMINED
    }

    /**
     * The language a text's dominant script names, or null when the script does not name one (Latin, or a text with no letters).
     */
    fun fromScript(text: String): String? {
        val counts = HashMap<Character.UnicodeScript, Int>()
        text.codePoints().forEach { codePoint ->
            if (Character.isLetter(codePoint)) {
                val script = Character.UnicodeScript.of(codePoint)
                counts[script] = (counts[script] ?: 0) + 1
            }
        }
        val dominant = counts.maxByOrNull { it.value }?.key ?: return null
        return when (dominant) {
            Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> null

            // Japanese is written with kana beside its Han characters, Chinese with Han alone.
            Character.UnicodeScript.HAN -> if (kanaCount(counts) > 0) "ja" else "zh"

            Character.UnicodeScript.CYRILLIC -> cyrillicLanguage(text)

            Character.UnicodeScript.ARABIC -> arabicScriptLanguage(text)

            else -> SCRIPT_LANGUAGES[dominant]
        }
    }

    /** The fonts a document in [language] sets its complex and East Asian scripts in. */
    fun fontsFor(language: String): ScriptFonts = when (primary(language)) {
        "ar", "fa", "ur", "he" -> ScriptFonts(complex = "Arial", eastAsia = null)
        "hi", "mr", "ne", "sa", "bn", "pa", "gu", "ta", "te", "kn", "ml" -> ScriptFonts(complex = "Nirmala UI", eastAsia = null)
        "th" -> ScriptFonts(complex = "Leelawadee UI", eastAsia = null)
        "zh" -> ScriptFonts(complex = null, eastAsia = "Microsoft YaHei")
        "ja" -> ScriptFonts(complex = null, eastAsia = "Yu Gothic")
        "ko" -> ScriptFonts(complex = null, eastAsia = "Malgun Gothic")
        else -> ScriptFonts(complex = null, eastAsia = null)
    }

    /** Whether a document in [language] reads right to left. */
    fun isRightToLeft(language: String): Boolean = primary(language) in RIGHT_TO_LEFT

    /**
     * The tag Word and PowerPoint take for [language]: a BCP 47 tag as it is, or the default English tag when the language is not known.
     */
    fun wordTag(language: String): String = if (language.isBlank() || language == UNDETERMINED) DEFAULT_WORD_TAG else language

    /** The primary subtag of a tag, in lower case: `ar` for `ar-SA`. */
    private fun primary(language: String): String = language.substringBefore('-').substringBefore('_').lowercase()

    private fun kanaCount(counts: Map<Character.UnicodeScript, Int>): Int =
        (counts[Character.UnicodeScript.HIRAGANA] ?: 0) + (counts[Character.UnicodeScript.KATAKANA] ?: 0)

    /**
     * Russian unless the text carries a letter that only another Cyrillic language uses: the Ukrainian, Belarusian, Serbian or
     * Macedonian letters below. Those are named instead, so a Ukrainian text is not tagged as Russian.
     */
    private fun cyrillicLanguage(text: String): String = when {
        text.any { it in UKRAINIAN_LETTERS } -> "uk"
        text.any { it in BELARUSIAN_LETTERS } -> "be"
        text.any { it in SERBIAN_LETTERS } -> "sr"
        text.any { it in MACEDONIAN_LETTERS } -> "mk"
        else -> "ru"
    }

    /**
     * Arabic unless the text carries a letter that Arabic does not use: Urdu's retroflex letters and its final yeh, or Persian's four
     * letters (pe, che, zhe, gaf) and its own kaf and yeh. Urdu is checked first, because it uses the Persian letters as well. A Persian
     * flyer was otherwise tagged as Arabic, and Word checked its spelling with the Arabic dictionary.
     */
    private fun arabicScriptLanguage(text: String): String = when {
        text.any { it in URDU_LETTERS } -> "ur"
        text.any { it in PERSIAN_LETTERS } -> "fa"
        else -> "ar"
    }

    private val SCRIPT_LANGUAGES: Map<Character.UnicodeScript, String> = mapOf(
        Character.UnicodeScript.ARABIC to "ar",
        Character.UnicodeScript.HEBREW to "he",
        Character.UnicodeScript.DEVANAGARI to "hi",
        Character.UnicodeScript.BENGALI to "bn",
        Character.UnicodeScript.GURMUKHI to "pa",
        Character.UnicodeScript.GUJARATI to "gu",
        Character.UnicodeScript.TAMIL to "ta",
        Character.UnicodeScript.TELUGU to "te",
        Character.UnicodeScript.KANNADA to "kn",
        Character.UnicodeScript.MALAYALAM to "ml",
        Character.UnicodeScript.THAI to "th",
        Character.UnicodeScript.HANGUL to "ko",
        Character.UnicodeScript.HIRAGANA to "ja",
        Character.UnicodeScript.KATAKANA to "ja",
        Character.UnicodeScript.GREEK to "el",
        Character.UnicodeScript.ARMENIAN to "hy",
        Character.UnicodeScript.GEORGIAN to "ka",
    )

    private val RIGHT_TO_LEFT = setOf("ar", "fa", "ur", "he")
    private const val UKRAINIAN_LETTERS = "іїєґІЇЄҐ"
    private const val BELARUSIAN_LETTERS = "ўЎ"
    private const val SERBIAN_LETTERS = "ђћљњџјЂЋЉЊЏЈ"
    private const val MACEDONIAN_LETTERS = "ѓќѕЃЌЅ"

    /** Tteh, ddal, rreh, noon ghunna and yeh barree. */
    private const val URDU_LETTERS = "ٹڈڑںے"

    /** Peh, tcheh, jeh, gaf, keheh and Farsi yeh. */
    private const val PERSIAN_LETTERS = "پچژگکی"
}
