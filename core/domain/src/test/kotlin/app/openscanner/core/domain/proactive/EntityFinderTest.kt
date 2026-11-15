// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class EntityFinderTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val today = LocalDate.of(2026, 10, 17)

    private fun find(text: String, locale: Locale = gb) = EntityFinder.find(text, pageIndex = 2, locale = locale, today = today)

    private fun only(text: String, kind: EntityKind): FoundEntity {
        val found = find(text).filter { it.kind == kind }
        assertThat(found).hasSize(1)
        return found.single()
    }

    // ------------------------------------------------------------------ phones

    @Test
    fun an_international_phone_number_keeps_its_plus_and_its_digits() {
        val phone = only("Call +44 20 7946 0958 about it", EntityKind.PHONE)

        assertThat(phone.text).isEqualTo("+44 20 7946 0958")
        assertThat(phone.value).isEqualTo("+442079460958")
    }

    @Test
    fun a_national_number_in_digit_groups_is_a_phone_number() {
        val phone = only("Tel 030 123 45 67", EntityKind.PHONE)

        assertThat(phone.text).isEqualTo("030 123 45 67")
        assertThat(phone.value).isEqualTo("0301234567")
    }

    @Test
    fun a_policy_number_of_digit_groups_is_not_a_phone_number() {
        assertThat(find("Policy 1234-567890").filter { it.kind == EntityKind.PHONE }).isEmpty()
    }

    @Test
    fun a_number_after_a_phone_label_is_a_phone_number_even_without_the_trunk_zero() {
        val phone = only("Telefon: 30 123 45 67", EntityKind.PHONE)

        assertThat(phone.value).isEqualTo("301234567")
    }

    @Test
    fun a_short_reference_number_is_not_a_phone_number() {
        assertThat(find("Ref 12345").filter { it.kind == EntityKind.PHONE }).isEmpty()
    }

    @Test
    fun a_date_with_dots_is_a_date_and_not_a_phone_number() {
        val found = find("Due 17.10.2026")

        assertThat(found.map { it.kind }).containsExactly(EntityKind.DATE)
    }

    // ------------------------------------------------------------------ e-mail and links

    @Test
    fun an_e_mail_address_is_found_and_lower_cased_for_the_action() {
        val mail = only("Write to Billing@Acme.co.uk today", EntityKind.EMAIL)

        assertThat(mail.text).isEqualTo("Billing@Acme.co.uk")
        assertThat(mail.value).isEqualTo("billing@acme.co.uk")
    }

    @Test
    fun the_domain_of_an_e_mail_address_is_not_also_a_link() {
        val found = find("Mail info@acme.com now")

        assertThat(found.map { it.kind }).containsExactly(EntityKind.EMAIL)
    }

    @Test
    fun a_web_address_without_a_scheme_is_opened_as_https() {
        val link = only("See www.acme.com/pay for details", EntityKind.URL)

        assertThat(link.text).isEqualTo("www.acme.com/pay")
        assertThat(link.value).isEqualTo("https://www.acme.com/pay")
    }

    @Test
    fun a_web_address_that_already_has_a_scheme_is_kept_as_it_is() {
        val link = only("Details at https://pay.example.org/inv?id=7.", EntityKind.URL)

        assertThat(link.text).isEqualTo("https://pay.example.org/inv?id=7")
        assertThat(link.value).isEqualTo("https://pay.example.org/inv?id=7")
    }

    @Test
    fun a_bare_domain_with_a_common_suffix_is_a_link() {
        assertThat(find("Visit acme.io").map { it.kind }).containsExactly(EntityKind.URL)
    }

    // ------------------------------------------------------------------ dates and amounts

    @Test
    fun a_written_date_is_found_with_its_iso_value() {
        val date = only("Issued 3 Mar 2026", EntityKind.DATE)

        assertThat(date.value).isEqualTo("2026-03-03")
    }

    @Test
    fun a_sum_with_a_leading_currency_symbol_is_an_amount() {
        val amount = only("Total €1.250,00 including VAT", EntityKind.AMOUNT)

        assertThat(amount.text).isEqualTo("€1.250,00")
        assertThat(amount.value).isEqualTo("€1.250,00")
    }

    @Test
    fun a_dollar_sum_is_an_amount() {
        assertThat(only("Balance $12.50", EntityKind.AMOUNT).text).isEqualTo("$12.50")
    }

    @Test
    fun a_sum_with_a_trailing_currency_code_is_an_amount() {
        assertThat(only("Paid 99,90 EUR", EntityKind.AMOUNT).text).isEqualTo("99,90 EUR")
    }

    @Test
    fun a_plain_number_with_no_currency_is_not_an_amount() {
        assertThat(find("Quantity 1,250").filter { it.kind == EntityKind.AMOUNT }).isEmpty()
    }

    // ------------------------------------------------------------------ addresses

    @Test
    fun a_number_before_a_lower_case_street_word_is_not_an_address() {
        assertThat(find("Send 2 via post").filter { it.kind == EntityKind.ADDRESS }).isEmpty()
    }

    @Test
    fun a_street_address_with_a_house_number_is_an_address() {
        val address = only("Deliver to 14 MG Road, Bengaluru", EntityKind.ADDRESS)

        assertThat(address.text).isEqualTo("14 MG Road")
        assertThat(address.value).isEqualTo("14 MG Road")
    }

    @Test
    fun a_german_street_and_number_is_an_address() {
        val address = only("Hauptstraße 5, 10115 Berlin", EntityKind.ADDRESS)

        assertThat(address.text).isEqualTo("Hauptstraße 5")
    }

    // ------------------------------------------------------------------ the rules between kinds

    @Test
    fun a_sum_with_a_thousands_separator_is_not_also_a_phone_number() {
        val found = find("Total €1.250,00")

        assertThat(found.map { it.kind }).containsExactly(EntityKind.AMOUNT)
    }

    @Test
    fun a_text_with_several_kinds_gives_each_in_reading_order() {
        val found = find("Call +44 20 7946 0958, write to ops@acme.com, due 17.10.2026")

        assertThat(found.map { it.kind }).containsExactly(EntityKind.PHONE, EntityKind.EMAIL, EntityKind.DATE).inOrder()
    }

    @Test
    fun every_entity_carries_the_page_it_was_found_on() {
        assertThat(find("ops@acme.com").map { it.pageIndex }).containsExactly(2)
    }

    @Test
    fun plain_text_with_nothing_to_act_on_gives_nothing() {
        assertThat(find("Thank you for your business")).isEmpty()
    }

    @Test
    fun the_phone_helper_keeps_a_leading_plus_and_drops_the_rest() {
        assertThat(EntityFinder.phoneNumber("+44 (0) 20-7946 0958")).isEqualTo("+4402079460958")
        assertThat(EntityFinder.phoneNumber("030 123 4567")).isEqualTo("0301234567")
    }

    @Test
    fun the_web_address_helper_adds_https_only_when_the_scheme_is_missing() {
        assertThat(EntityFinder.webAddress("acme.com")).isEqualTo("https://acme.com")
        assertThat(EntityFinder.webAddress("HTTP://acme.com")).isEqualTo("HTTP://acme.com")
    }

    @Test
    fun a_total_under_its_label_with_no_currency_is_an_amount() {
        val amount = only("TOTAL 14.56", EntityKind.AMOUNT)

        assertThat(amount.text).isEqualTo("14.56")
        assertThat(amount.value).isEqualTo("14.56")
    }

    @Test
    fun a_total_written_without_thousands_separators_is_an_amount() {
        assertThat(only("TOTAL 1250.00", EntityKind.AMOUNT).text).isEqualTo("1250.00")
        assertThat(only("Total 1,250.00", EntityKind.AMOUNT).text).isEqualTo("1,250.00")
    }

    @Test
    fun a_receipt_sum_is_an_amount_and_its_line_prices_are_not() {
        val amounts = find("Brot Vollkorn   2,49\nSUMME   14,56\nBar  20,00").filter { it.kind == EntityKind.AMOUNT }

        assertThat(amounts.map { it.text }).containsExactly("14,56")
    }

    @Test
    fun a_total_with_a_currency_is_one_amount_with_the_currency() {
        assertThat(only("Total: EUR 14,56", EntityKind.AMOUNT).text).isEqualTo("EUR 14,56")
    }

    @Test
    fun an_accented_label_in_capitals_introduces_a_total() {
        assertThat(only("MONTANT TOTAL 120,00", EntityKind.AMOUNT).text).isEqualTo("120,00")
    }

    @Test
    fun a_count_or_a_date_after_a_total_label_is_not_an_amount() {
        assertThat(find("Total 3 items").filter { it.kind == EntityKind.AMOUNT }).isEmpty()
        assertThat(find("Total due 17.10.2026").filter { it.kind == EntityKind.AMOUNT }).isEmpty()
    }
}
