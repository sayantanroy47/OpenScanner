// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pii

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

/** The reference vectors each published check comes with, and the near misses a check must refuse. */
class PiiValidatorsTest {
    private val today = LocalDate.of(2026, 10, 17)

    // ---------------------------------------------------------------- Luhn

    @Test
    fun a_published_test_card_number_passes_luhn() {
        assertThat(PiiValidators.luhn("4111111111111111")).isTrue()
        assertThat(PiiValidators.luhn("5555555555554444")).isTrue()
        assertThat(PiiValidators.luhn("378282246310005")).isTrue()
    }

    @Test
    fun a_card_number_with_its_check_digit_changed_fails_luhn() {
        assertThat(PiiValidators.luhn("4111111111111112")).isFalse()
        assertThat(PiiValidators.luhn("4111111111111113")).isFalse()
    }

    @Test
    fun luhn_refuses_empty_single_and_non_digit_input() {
        assertThat(PiiValidators.luhn("")).isFalse()
        assertThat(PiiValidators.luhn("0")).isFalse()
        assertThat(PiiValidators.luhn("4111-1111")).isFalse()
        assertThat(PiiValidators.luhn("4111 1111")).isFalse()
    }

    @Test
    fun a_card_prefix_must_belong_to_a_known_network_and_length() {
        assertThat(PiiValidators.cardNetworkPlausible("4111111111111111")).isTrue()
        assertThat(PiiValidators.cardNetworkPlausible("5555555555554444")).isTrue()
        assertThat(PiiValidators.cardNetworkPlausible("378282246310005")).isTrue()
        assertThat(PiiValidators.cardNetworkPlausible("6011111111111117")).isTrue()
        assertThat(PiiValidators.cardNetworkPlausible("3530111333300000")).isTrue()
    }

    @Test
    fun a_number_with_no_card_prefix_or_the_wrong_length_is_not_a_card() {
        // An order reference: starts with 1, which no network issues.
        assertThat(PiiValidators.cardNetworkPlausible("1234567890123456")).isFalse()
        // Visa must be 16 or 19 digits; 15 is not a Visa length.
        assertThat(PiiValidators.cardNetworkPlausible("411111111111111")).isFalse()
        // A 13-digit run is a product barcode (EAN-13) far more often than a card, so it is not a card (A12d-002).
        assertThat(PiiValidators.cardNetworkPlausible("4111111111111")).isFalse()
        assertThat(PiiValidators.cardNetworkPlausible("4000000000006")).isFalse()
        assertThat(PiiValidators.cardNetworkPlausible("5000000000008")).isFalse()
        // American Express is always fifteen digits.
        assertThat(PiiValidators.cardNetworkPlausible("3782822463100050")).isFalse()
        assertThat(PiiValidators.cardNetworkPlausible("41111a1111111111")).isFalse()
    }

    // ---------------------------------------------------------------- IBAN

    @Test
    fun published_example_ibans_pass_mod_97() {
        assertThat(PiiValidators.iban("GB82WEST12345698765432")).isTrue()
        assertThat(PiiValidators.iban("DE89370400440532013000")).isTrue()
        assertThat(PiiValidators.iban("NL91ABNA0417164300")).isTrue()
        assertThat(PiiValidators.iban("FR1420041010050500013M02606")).isTrue()
    }

    @Test
    fun an_iban_whose_check_digits_are_wrong_fails_mod_97() {
        assertThat(PiiValidators.iban("GB83WEST12345698765432")).isFalse()
        assertThat(PiiValidators.iban("GB00WEST12345698765432")).isFalse()
        assertThat(PiiValidators.iban("DE89370400440532013001")).isFalse()
    }

    @Test
    fun an_iban_of_the_wrong_length_for_its_country_is_refused_even_if_mod_97_holds() {
        // GB is 22 characters; a 21-character string is refused before the arithmetic.
        assertThat(PiiValidators.iban("GB82WEST1234569876543")).isFalse()
    }

    @Test
    fun an_iban_refuses_short_long_and_malformed_input() {
        assertThat(PiiValidators.iban("GB82")).isFalse()
        assertThat(PiiValidators.iban("GB82WEST12345698765432GB82WEST")).isFalse()
        assertThat(PiiValidators.iban("1282WEST12345698765432")).isFalse()
        assertThat(PiiValidators.iban("GB82WEST-2345698765432")).isFalse()
    }

    // ---------------------------------------------------------------- Verhoeff

    @Test
    fun the_verhoeff_reference_vector_passes() {
        assertThat(PiiValidators.verhoeff("2363")).isTrue()
    }

    @Test
    fun a_twelve_digit_number_with_a_valid_check_digit_passes_verhoeff() {
        assertThat(PiiValidators.verhoeff("234567890124")).isTrue()
    }

    @Test
    fun verhoeff_catches_every_single_digit_change_of_a_valid_number() {
        val valid = "234567890124"
        for (position in valid.indices) {
            for (digit in '0'..'9') {
                if (digit == valid[position]) continue
                val changed = valid.substring(0, position) + digit + valid.substring(position + 1)
                assertThat(PiiValidators.verhoeff(changed)).isFalse()
            }
        }
    }

    @Test
    fun verhoeff_catches_an_adjacent_transposition() {
        assertThat(PiiValidators.verhoeff("234567890142")).isFalse()
    }

    @Test
    fun verhoeff_refuses_empty_and_non_digit_input() {
        assertThat(PiiValidators.verhoeff("")).isFalse()
        assertThat(PiiValidators.verhoeff("2345 6789 0124")).isFalse()
    }

    // ---------------------------------------------------------------- PAN

    @Test
    fun a_pan_with_a_holder_type_letter_passes() {
        assertThat(PiiValidators.indianPan("ABCPE1234F")).isTrue()
        assertThat(PiiValidators.indianPan("ABCCE1234F")).isTrue()
        assertThat(PiiValidators.indianPan("ABCHE1234F")).isTrue()
    }

    @Test
    fun a_pan_whose_fourth_letter_is_not_a_holder_type_fails() {
        assertThat(PiiValidators.indianPan("ABCXE1234F")).isFalse()
        assertThat(PiiValidators.indianPan("ABCZE1234F")).isFalse()
    }

    @Test
    fun a_pan_has_the_exact_letter_digit_layout() {
        assertThat(PiiValidators.indianPan("ABCPE123F")).isFalse()
        assertThat(PiiValidators.indianPan("ABCPE12345F")).isFalse()
        assertThat(PiiValidators.indianPan("ABCPEA234F")).isFalse()
        assertThat(PiiValidators.indianPan("1BCPE1234F")).isFalse()
        assertThat(PiiValidators.indianPan("ABCPE1234f")).isFalse()
    }

    // ---------------------------------------------------------------- SSN

    @Test
    fun a_social_security_number_with_valid_ranges_passes() {
        assertThat(PiiValidators.ussSsn("123", "45", "6789")).isTrue()
        assertThat(PiiValidators.ussSsn("899", "01", "0001")).isTrue()
    }

    @Test
    fun the_never_issued_ssn_ranges_fail() {
        assertThat(PiiValidators.ussSsn("000", "45", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("666", "45", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("900", "45", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("987", "45", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("123", "00", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("123", "45", "0000")).isFalse()
    }

    @Test
    fun an_ssn_with_the_wrong_lengths_or_letters_fails() {
        assertThat(PiiValidators.ussSsn("12", "45", "6789")).isFalse()
        assertThat(PiiValidators.ussSsn("12A", "45", "6789")).isFalse()
    }

    // ---------------------------------------------------------------- email

    @Test
    fun an_ordinary_address_is_an_email() {
        assertThat(PiiValidators.email("john.doe@example.com")).isTrue()
        assertThat(PiiValidators.email("anna@mail.co.uk")).isTrue()
    }

    @Test
    fun an_address_with_a_malformed_part_is_not() {
        assertThat(PiiValidators.email("john..doe@example.com")).isFalse()
        assertThat(PiiValidators.email(".john@example.com")).isFalse()
        assertThat(PiiValidators.email("john@localhost")).isFalse()
        assertThat(PiiValidators.email("john@example.c")).isFalse()
        assertThat(PiiValidators.email("john@@example.com")).isFalse()
        assertThat(PiiValidators.email("john@-example.com")).isFalse()
        assertThat(PiiValidators.email("@example.com")).isFalse()
    }

    // ---------------------------------------------------------------- birth dates

    @Test
    fun a_real_past_date_is_a_plausible_birth_date() {
        assertThat(PiiValidators.plausibleBirthDate(1990, 8, 14, today)).isTrue()
        assertThat(PiiValidators.plausibleBirthDate(2000, 2, 29, today)).isTrue()
    }

    @Test
    fun an_impossible_or_future_date_is_not_a_birth_date() {
        assertThat(PiiValidators.plausibleBirthDate(1990, 2, 31, today)).isFalse()
        assertThat(PiiValidators.plausibleBirthDate(1900, 2, 29, today)).isFalse()
        assertThat(PiiValidators.plausibleBirthDate(2027, 1, 1, today)).isFalse()
        assertThat(PiiValidators.plausibleBirthDate(1899, 12, 31, today)).isFalse()
        assertThat(PiiValidators.plausibleBirthDate(1990, 13, 1, today)).isFalse()
    }
}
