// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import java.security.SecureRandom

/**
 * A passphrase the app makes for someone who does not want to think of one (A11-012): six words from the EFF long word list, such as
 * `cobalt-unsaid-reprint-thimble-easel-gumball`.
 *
 * Each word is drawn from the 7,776 of the list with [SecureRandom], which is uniform over it, so the result carries about 77 random
 * bits. Real words are far easier than random letters to copy onto paper and to type back on a phone, and the list was chosen so that
 * none is a rude word, a homophone of another or a prefix of another.
 */
object PassphraseGenerator {
    const val WORDS = 6
    const val WORD_LIST_SIZE = 7_776
    const val SEPARATOR = '-'

    /** The EFF Large Wordlist (eff.org/dice, CC BY 3.0 US) as published: a line is a dice roll, a tab and a word. */
    private const val RESOURCE_PATH = "/app/openscanner/feature/backup/impl/eff_large_wordlist.txt"

    /** The list, read once. A short list would quietly weaken every passphrase, so anything but the whole list is an error. */
    val wordList: List<String> by lazy {
        val stream = checkNotNull(PassphraseGenerator::class.java.getResourceAsStream(RESOURCE_PATH)) { "the word list is not in the app" }
        val words = stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() }.map { it.substringAfter('\t').trim() }.toList()
        }
        check(words.toSet().size == WORD_LIST_SIZE) { "the word list is damaged" }
        words
    }

    /** A new passphrase. [random] is the source of every word; tests pass a seeded one. */
    fun generate(random: SecureRandom = SecureRandom()): String =
        (1..WORDS).joinToString(SEPARATOR.toString()) { wordList[random.nextInt(wordList.size)] }
}
