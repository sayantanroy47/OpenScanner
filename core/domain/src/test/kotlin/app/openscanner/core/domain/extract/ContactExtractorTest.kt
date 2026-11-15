// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ContactExtractorTest {
    private fun card() = ocrPage(
        "Priya Raman" to 0.09f,
        "Senior Product Manager" to 0.05f,
        "Northwind Technologies Pvt Ltd" to 0.06f,
        "M: +91 98765 43210" to 0.04f,
        "T: +91 (80) 4123 4567" to 0.04f,
        "Fax: +91 80 4123 4568" to 0.04f,
        "priya.raman@northwind.example" to 0.04f,
        "www.northwind.example" to 0.04f,
        "14 MG Road, Indiranagar" to 0.04f,
        "Bengaluru 560038" to 0.04f,
    )

    @Test
    fun the_name_is_the_largest_line_and_the_title_and_company_follow() {
        val draft = ContactExtractor.extract(card())

        assertThat(draft.name).isEqualTo("Priya Raman")
        assertThat(draft.title).isEqualTo("Senior Product Manager")
        assertThat(draft.company).isEqualTo("Northwind Technologies Pvt Ltd")
    }

    @Test
    fun phones_keep_the_label_printed_with_them() {
        val draft = ContactExtractor.extract(card())

        assertThat(draft.phones.map { it.label })
            .containsExactly(PhoneLabel.MOBILE, PhoneLabel.WORK, PhoneLabel.FAX).inOrder()
        assertThat(draft.phones.first().number).isEqualTo("+91 98765 43210")
    }

    @Test
    fun an_email_and_a_website_are_found_and_the_website_is_not_the_emails_domain() {
        val draft = ContactExtractor.extract(card())

        assertThat(draft.emails).containsExactly("priya.raman@northwind.example")
        assertThat(draft.websites).containsExactly("www.northwind.example")
    }

    @Test
    fun the_address_is_the_street_and_the_postal_lines_together() {
        val draft = ContactExtractor.extract(card())

        assertThat(draft.address).isEqualTo("14 MG Road, Indiranagar, Bengaluru 560038")
    }

    @Test
    fun contact_lines_are_not_mistaken_for_the_name() {
        val draft = ContactExtractor.extract(card())

        assertThat(draft.name).doesNotContain("@")
        assertThat(draft.title).doesNotContain("+91")
    }

    @Test
    fun a_card_with_the_company_on_top_and_a_smaller_name_still_finds_both() {
        val draft = ContactExtractor.extract(
            ocrPage(
                "ACME Consulting LLC" to 0.08f,
                "John Smith" to 0.06f,
                "Managing Director" to 0.04f,
                "john@acme.example" to 0.04f,
                "+1 (415) 555-0134" to 0.04f,
                "500 Market Street, Suite 200" to 0.04f,
                "San Francisco, CA 94105" to 0.04f,
            ),
        )

        assertThat(draft.name).isEqualTo("John Smith")
        assertThat(draft.company).isEqualTo("ACME Consulting LLC")
        assertThat(draft.title).isEqualTo("Managing Director")
        assertThat(draft.phones.map { it.number }).containsExactly("+1 (415) 555-0134")
        assertThat(draft.address).isEqualTo("500 Market Street, Suite 200, San Francisco, CA 94105")
    }

    @Test
    fun a_date_is_not_a_phone_number() {
        val draft = ContactExtractor.extract(plainPage("Valid until 12/05/2027", "Jane Doe"))

        assertThat(draft.phones).isEmpty()
    }

    @Test
    fun a_page_with_nothing_on_it_gives_an_empty_draft() {
        assertThat(ContactExtractor.extract(emptyList()).isEmpty).isTrue()
    }

    @Test
    fun the_same_number_printed_twice_is_one_number() {
        val draft = ContactExtractor.extract(plainPage("Tel +44 20 7946 0958", "Phone +44 20 7946 0958"))

        assertThat(draft.phones).hasSize(1)
    }

    @Test
    fun a_name_printed_on_the_line_of_its_e_mail_address_is_still_the_name() {
        val draft = ContactExtractor.extract(ocrPage("Jane Doe  jane@acme.example" to 0.06f, "Head of Design" to 0.04f))

        assertThat(draft.name).isEqualTo("Jane Doe")
        assertThat(draft.emails).containsExactly("jane@acme.example")
    }

    @Test
    fun a_company_printed_on_the_line_of_a_phone_number_is_still_the_company() {
        val draft = ContactExtractor.extract(
            ocrPage("Priya Raman" to 0.09f, "Northwind Technologies Ltd, +91 80 4123 4567" to 0.04f),
        )

        assertThat(draft.company).isEqualTo("Northwind Technologies Ltd")
        assertThat(draft.phones.map { it.number }).containsExactly("+91 80 4123 4567")
    }

    @Test
    fun a_name_in_a_script_without_capitals_is_a_name() {
        val draft = ContactExtractor.extract(ocrPage("أحمد علي" to 0.08f, "Engineer" to 0.04f))

        assertThat(draft.name).isEqualTo("أحمد علي")
    }

    @Test
    fun a_number_that_runs_into_a_street_address_stops_before_the_house_number() {
        assertThat(ContactExtractor.phonesOf("+44 20 7946 0958 12 Baker Street").map { it.number })
            .containsExactly("+44 20 7946 0958")
    }

    @Test
    fun a_phone_line_with_a_street_address_keeps_the_address_without_the_number() {
        val draft = ContactExtractor.extract(ocrPage("Jane Doe" to 0.09f, "+44 20 7946 0958 12 Baker Street" to 0.04f))

        assertThat(draft.name).isEqualTo("Jane Doe")
        assertThat(draft.phones.map { it.number }).containsExactly("+44 20 7946 0958")
        assertThat(draft.address).isEqualTo("12 Baker Street")
    }

    @Test
    fun an_extension_after_a_number_is_not_part_of_the_number() {
        assertThat(ContactExtractor.phonesOf("Tel +44 20 7946 0958 ext 12").map { it.number }).containsExactly("+44 20 7946 0958")
        assertThat(ContactExtractor.phonesOf("Tel +44 20 7946 0958 x12").map { it.number }).containsExactly("+44 20 7946 0958")
    }

    @Test
    fun long_valid_international_numbers_match_in_full() {
        assertThat(ContactExtractor.phonesOf("Tel +49 30 1234 5678 90").map { it.number }).containsExactly("+49 30 1234 5678 90")
        assertThat(ContactExtractor.phonesOf("Tel +358 40 123 4567 89").map { it.number }).containsExactly("+358 40 123 4567 89")
        assertThat(ContactExtractor.phonesOf("Tel +4420794609581").map { it.number }).containsExactly("+4420794609581")
    }

    @Test
    fun a_title_before_the_name_does_not_stop_the_name_being_read() {
        val draft = ContactExtractor.extract(ocrPage("Dr. Jane Doe" to 0.08f, "Cardiologist" to 0.04f))

        assertThat(draft.name).isEqualTo("Dr. Jane Doe")
        assertThat(draft.title).isEqualTo("Cardiologist")
    }
}
