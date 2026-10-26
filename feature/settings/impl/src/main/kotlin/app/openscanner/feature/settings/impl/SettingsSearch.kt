// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.ui.SettingsGroup
import java.text.Normalizer
import java.util.Locale

/*
 * Search across every setting (Milestone R, R.13, pick S2). A pure matcher, so the rules are plain JVM tests: the text is folded
 * (lower case, accents removed), each word of the query must match the row's words, its keywords or the names of the page it sits
 * on, and a few words a person would type are mapped to the words the app uses ("password" to PIN and passphrase).
 */

/** Which page a search result opens (R.13b): the room's page, its Advanced page, or the Network page. */
enum class SettingsSearchPage { ROOM, ADVANCED, NETWORK }

/**
 * One place search can land: a row ([entryId] set) or a whole section page ([entryId] null). [pathTitles] names the page it sits
 * on, from the room down (the room, the section, a sub-page when there is one). [page] says which screen opens it (R.13b).
 */
data class SettingsSearchItem(
    val group: SettingsGroup,
    val sectionId: String,
    val entryId: String?,
    val title: String,
    val pathTitles: List<String>,
    val keywords: List<String> = emptyList(),
    val page: SettingsSearchPage = SettingsSearchPage.ROOM,
)

/** One match, with the score that orders the results: a match on a row's own name ranks above one on a keyword or a page name. */
data class SettingsSearchResult(val item: SettingsSearchItem, val score: Int)

object SettingsSearch {
    /**
     * The words a person types, to the words OpenScanner uses. Keys are the typed form and values are what they also match; both
     * are folded before use, so "Wi‑Fi" and "wifi" are the same key.
     */
    private val synonyms: Map<String, List<String>> = mapOf(
        "password" to listOf("pin", "passphrase", "passcode", "lock"),
        "passcode" to listOf("pin", "passphrase"),
        "passphrase" to listOf("pin"),
        "dark" to listOf("theme", "lamplight", "ink", "night", "black", "look"),
        "night" to listOf("theme", "dark"),
        "wifi" to listOf("wi-fi", "network", "wireless"),
        "wi-fi" to listOf("network", "wifi"),
        "wireless" to listOf("network", "wi-fi"),
        "mobile data" to listOf("network", "mobile", "cellular"),
        "cellular" to listOf("mobile data", "network"),
        "ocr" to listOf("text recognition", "recognition", "recognised text", "text"),
        "languages" to listOf("language", "language pack"),
        "sound" to listOf("shutter"),
        "crash" to listOf("crash report", "crash reports", "closes"),
        "backup" to listOf("restore", "backup"),
        "email" to listOf("mail", "email"),
        "trash" to listOf("delete", "trash"),
        "lock" to listOf("app lock", "biometric", "pin"),
    )

    /** The synonyms a query used, by their key, so the screen can explain one of them ("OpenScanner calls these a PIN"). */
    fun synonymsUsed(query: String): Set<String> {
        val folded = fold(query)
        if (folded.isBlank()) return emptySet()
        val words = folded.split(WORD_BREAK).filter { it.isNotEmpty() }.toSet()
        return synonyms.keys.filterTo(mutableSetOf()) { key ->
            if (' ' in key) folded.contains(key) else key in words
        }
    }

    /**
     * Every item the [query] matches, best first. Results keep the input order where scores tie. A blank query matches nothing:
     * the screen shows its hint instead.
     */
    fun search(query: String, items: List<SettingsSearchItem>): List<SettingsSearchResult> {
        val folded = fold(query)
        if (folded.isBlank()) return emptyList()
        val groups = queryGroups(folded)
        return items.mapIndexedNotNull { index, item ->
            val score = scoreOf(item, groups) ?: return@mapIndexedNotNull null
            index to SettingsSearchResult(item, score)
        }.sortedWith(compareByDescending<Pair<Int, SettingsSearchResult>> { it.second.score }.thenBy { it.first })
            .map { it.second }
    }

    /**
     * The query, split into the words it asks for. Each word is one requirement: a word that is a synonym key also asks for its
     * synonyms, and a phrase key ("mobile data") replaces the two words it is made of. A word matches a row when the row says it
     * or one of its synonyms.
     */
    private fun queryGroups(folded: String): List<List<String>> {
        val phrases = synonyms.keys.filter { ' ' in it && folded.contains(it) }
        val remaining = phrases.fold(folded) { text, phrase -> text.replace(phrase, " ") }
        val words = remaining.split(WORD_BREAK).filter { it.isNotEmpty() }.distinct()
        val fromPhrases = phrases.map { phrase -> listOf(phrase) + synonyms.getValue(phrase) }
        val fromWords = words.map { word -> listOf(word) + synonyms[word].orEmpty() }
        return fromPhrases + fromWords
    }

    /**
     * The score of [item] for every requirement, or null when one requirement is not met. The first alternative of a
     * requirement is the word the person typed; the rest are synonyms, which match a row's name or keywords but never the
     * names of its page, so "OCR" finds the text recognition rows and not every row of a room called "Scanning and text".
     */
    private fun scoreOf(item: SettingsSearchItem, groups: List<List<String>>): Int? {
        val title = Haystack(fold(item.title))
        val keywords = item.keywords.map { Haystack(fold(it)) }
        val path = item.pathTitles.map { Haystack(fold(it)) }
        var total = 0
        for (alternatives in groups) {
            val best = alternatives.mapIndexed { index, alternative ->
                when {
                    title.says(alternative) -> SCORE_TITLE_WORD
                    keywords.any { it.says(alternative) } -> SCORE_KEYWORD
                    index == 0 && path.any { it.says(alternative) } -> SCORE_PATH
                    else -> 0
                }
            }.maxOrNull() ?: 0
            if (best == 0) return null
            total += best
        }
        return total
    }

    /**
     * A folded text and its words. A single-word requirement matches the start of a word (so "pin" finds "Change PIN" and not
     * "shipping"); a phrase requirement ("mobile data") matches the text it appears in.
     */
    private class Haystack(private val text: String) {
        private val words: List<String> = text.split(WORD_BREAK).filter { it.isNotEmpty() }

        fun says(alternative: String): Boolean =
            if (' ' in alternative) text.contains(alternative) else words.any { it.startsWith(alternative) }
    }

    /** Lower case, accents removed, and typographic dashes and apostrophes made plain, so a typed word and a label agree. */
    fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(ACCENTS, "")
        .replace('‑', '-')
        .replace('–', '-')
        .replace('’', '\'')
        .lowercase(Locale.ROOT)
        .trim()

    private val WORD_BREAK = Regex("[\\s·›,.;:!?()\\[\\]\"“”']+")
    private val ACCENTS = Regex("\\p{Mn}+")

    private const val SCORE_TITLE_WORD = 4
    private const val SCORE_KEYWORD = 2
    private const val SCORE_PATH = 1
}
