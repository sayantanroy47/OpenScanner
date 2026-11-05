// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.security.SecureRandom

/** The passphrase the app makes for a person (A11-012): its shape, its word list and how strong it is. */
class PassphraseGeneratorTest {
    @Test
    fun `a generated passphrase is six words from the list`() {
        val words = PassphraseGenerator.generate(SecureRandom()).split(PassphraseGenerator.SEPARATOR)
        assertThat(words).hasSize(PassphraseGenerator.WORDS)
        assertThat(PassphraseGenerator.wordList).containsAtLeastElementsIn(words)
    }

    @Test
    fun `the shortest passphrase the list can make still reads as strong`() {
        val shortest = PassphraseGenerator.wordList.minBy { it.length }
        val phrase = List(PassphraseGenerator.WORDS) { shortest }.joinToString(PassphraseGenerator.SEPARATOR.toString())
        assertThat(PassphraseStrength.of(phrase)).isEqualTo(PassphraseStrength.STRONG)
    }

    @Test
    fun `two passphrases made in a row are not the same`() {
        val random = SecureRandom()
        assertThat(PassphraseGenerator.generate(random)).isNotEqualTo(PassphraseGenerator.generate(random))
    }

    @Test
    fun `the list is the whole published list and every word can be typed plainly`() {
        assertThat(PassphraseGenerator.wordList.first()).isEqualTo("abacus")
        assertThat(PassphraseGenerator.wordList.last()).isEqualTo("zoom")
        assertThat(PassphraseGenerator.wordList.toSet()).hasSize(PassphraseGenerator.WORD_LIST_SIZE)
        assertThat(PassphraseGenerator.wordList.all { word -> word.all { it in 'a'..'z' || it == '-' } }).isTrue()
    }
}
