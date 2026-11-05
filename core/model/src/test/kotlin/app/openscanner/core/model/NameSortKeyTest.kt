// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The stored sort key (A14b-006): accents and case do not move a name, numbers sort by value, and the keys order a list the way a
 * person reads it, which `COLLATE NOCASE` did not ("Éclair" after "Zebra").
 */
class NameSortKeyTest {
    private fun sorted(vararg names: String): List<String> = names.sortedWith(compareBy({ NameSortKey.of(it) }, { it }))

    @Test
    fun `accented initials sort with their letter, not after Z`() {
        assertThat(sorted("Zebra", "Éclair", "apple", "Ärzte", "Oslo", "Øresund"))
            .containsExactly("apple", "Ärzte", "Éclair", "Øresund", "Oslo", "Zebra").inOrder()
    }

    @Test
    fun `case and accents give the same key`() {
        assertThat(NameSortKey.of("Café")).isEqualTo(NameSortKey.of("CAFE"))
        assertThat(NameSortKey.of("Éclair")).isEqualTo("eclair")
    }

    @Test
    fun `letters with no decomposition are spelled out`() {
        assertThat(NameSortKey.of("Straße")).isEqualTo("strasse")
        assertThat(NameSortKey.of("ÆON")).isEqualTo("aeon")
        assertThat(NameSortKey.of("Łódź")).isEqualTo("lodz")
        assertThat(NameSortKey.of("Þór")).isEqualTo("thor")
    }

    @Test
    fun `numbers sort by their value`() {
        assertThat(sorted("Scan 10", "Scan 2", "Scan 1", "Scan 02b"))
            .containsExactly("Scan 1", "Scan 2", "Scan 02b", "Scan 10").inOrder()
        assertThat(NameSortKey.of("File 007")).isEqualTo(NameSortKey.of("File 7"))
    }

    @Test
    fun `full-width letters and spaces fold to plain ones`() {
        assertThat(NameSortKey.of("ＡＢＣ")).isEqualTo("abc")
        assertThat(NameSortKey.of("  Tax  return ")).isEqualTo("tax return")
    }

    @Test
    fun `greek and cyrillic fold case and accents`() {
        assertThat(NameSortKey.of("Ωμέγα")).isEqualTo("ωμεγα")
        assertThat(NameSortKey.of("ΟΔΟΣ")).isEqualTo(NameSortKey.of("οδος"))
        assertThat(sorted("Яблоко", "арбуз", "Бык")).containsExactly("арбуз", "Бык", "Яблоко").inOrder()
        // Й is a letter of its own, between И and К; Ё sorts as Е.
        assertThat(sorted("Кот", "Йод", "Игра")).containsExactly("Игра", "Йод", "Кот").inOrder()
        assertThat(NameSortKey.of("Ёлка")).isEqualTo("елка")
    }

    @Test
    fun `marks that are letters in their script are kept`() {
        // Devanagari vowel signs are not accents: dropping them would make two different words one.
        assertThat(NameSortKey.of("कि")).isNotEqualTo(NameSortKey.of("क"))
    }

    @Test
    fun `an empty or blank name has an empty key, and a long one is capped`() {
        assertThat(NameSortKey.of("")).isEmpty()
        assertThat(NameSortKey.of("   ")).isEmpty()
        assertThat(NameSortKey.of("a".repeat(500))).hasLength(NameSortKey.MAX_LENGTH)
    }

    @Test
    fun `the same name ignores case but not accents`() {
        assertThat(NameSortKey.sameName("Tax", " tax ")).isTrue()
        assertThat(NameSortKey.sameName("Café", "CAFÉ")).isTrue()
        assertThat(NameSortKey.sameName("año", "ano")).isFalse()
        // The same name always has the same key, so a lookup by key finds it.
        assertThat(NameSortKey.of("año")).isEqualTo(NameSortKey.of("ano"))
    }
}
