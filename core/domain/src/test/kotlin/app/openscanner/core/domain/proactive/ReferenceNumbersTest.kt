// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReferenceNumbersTest {
    @Test
    fun an_invoice_number_after_its_label_is_read_and_normalised() {
        assertThat(ReferenceNumbers.find("Invoice INV-1042")).containsExactly("INV1042")
    }

    @Test
    fun the_same_number_written_another_way_is_the_same_reference() {
        assertThat(ReferenceNumbers.find("invoice inv-1042")).containsExactly("INV1042")
        assertThat(ReferenceNumbers.find("invoice INV1042")).containsExactly("INV1042")
    }

    @Test
    fun a_policy_number_with_a_no_is_read() {
        assertThat(ReferenceNumbers.find("Policy No. 7712390")).containsExactly("7712390")
    }

    @Test
    fun a_reference_with_slashes_keeps_its_characters_once_normalised() {
        assertThat(ReferenceNumbers.find("Ref: AB/2026/7")).containsExactly("AB20267")
    }

    @Test
    fun a_german_invoice_number_is_read() {
        assertThat(ReferenceNumbers.find("Rechnungsnr. 2026-0091")).containsExactly("20260091")
    }

    @Test
    fun a_label_followed_by_a_word_is_not_a_reference() {
        assertThat(ReferenceNumbers.find("Invoice date and total")).isEmpty()
    }

    @Test
    fun a_bare_number_with_no_label_is_not_a_reference() {
        assertThat(ReferenceNumbers.find("Total 12.50 for 2026")).isEmpty()
    }

    @Test
    fun a_value_shorter_than_four_characters_is_not_a_reference() {
        assertThat(ReferenceNumbers.find("Ref 12")).isEmpty()
    }

    @Test
    fun a_year_after_a_label_is_not_a_reference() {
        assertThat(ReferenceNumbers.find("Case 2025")).isEmpty()
        assertThat(ReferenceNumbers.find("Account 2025-06")).isEmpty()
    }

    @Test
    fun a_value_with_no_digit_is_not_a_reference() {
        assertThat(ReferenceNumbers.find("Customer ABCDEF")).isEmpty()
    }

    @Test
    fun several_references_in_one_text_are_all_found_once() {
        val found = ReferenceNumbers.find("Invoice INV-1042, policy 7712390. Invoice INV-1042 again")

        assertThat(found).containsExactly("INV1042", "7712390")
    }
}
