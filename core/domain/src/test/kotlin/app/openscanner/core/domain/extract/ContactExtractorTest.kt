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
}
