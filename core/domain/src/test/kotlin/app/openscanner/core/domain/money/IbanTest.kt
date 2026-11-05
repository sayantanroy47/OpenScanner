// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A12c-118: an IBAN must have its country's registry length as well as passing the mod-97 check. */
class IbanTest {
    @Test
    fun the_registry_examples_of_several_countries_are_valid_at_their_own_lengths() {
        assertThat(Iban.isValid("GB82 WEST 1234 5698 7654 32")).isTrue()
        assertThat(Iban.isValid("DE89 3704 0044 0532 0130 00")).isTrue()
        assertThat(Iban.isValid("FR14 2004 1010 0505 0001 3M02 606")).isTrue()
        assertThat(Iban.isValid("NL91 ABNA 0417 1643 00")).isTrue()
    }

    @Test
    fun a_british_iban_one_character_short_is_refused_by_its_length() {
        assertThat(Iban.isValid("GB82 WEST 1234 5698 7654 3")).isFalse()
    }

    @Test
    fun a_british_iban_one_character_long_is_refused_by_its_length() {
        assertThat(Iban.isValid("GB82 WEST 1234 5698 7654 320")).isFalse()
    }

    @Test
    fun a_dutch_iban_with_the_length_of_a_german_one_is_refused() {
        // Dutch IBANs are 18 characters, so a 22-character string is refused by its length whatever its check digits.
        assertThat(Iban.isValid("NL91 ABNA 0417 1643 0012 34")).isFalse()
    }
}
