// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProfileMatchingTest {
    private fun matches(text: String): Set<ProfileField> = ProfileMatching.matchesOf(text)

    @Test
    fun `a name field asks for the full name`() {
        assertThat(matches("Name")).containsExactly(ProfileField.FULL_NAME)
        assertThat(matches("Applicant's full name")).containsExactly(ProfileField.FULL_NAME)
        assertThat(matches("Your name")).containsExactly(ProfileField.FULL_NAME)
        assertThat(matches("Name of applicant")).containsExactly(ProfileField.FULL_NAME)
    }

    @Test
    fun `a first or last name is its own entry, and not the full name`() {
        assertThat(matches("FirstName")).containsExactly(ProfileField.FIRST_NAME)
        assertThat(matches("First name")).containsExactly(ProfileField.FIRST_NAME)
        assertThat(matches("Given name")).containsExactly(ProfileField.FIRST_NAME)
        assertThat(matches("Last name")).containsExactly(ProfileField.LAST_NAME)
        assertThat(matches("Surname")).containsExactly(ProfileField.LAST_NAME)
        assertThat(matches("Family name")).containsExactly(ProfileField.LAST_NAME)
    }

    @Test
    fun `a name that is not the person's own is not offered the full name`() {
        assertThat(matches("Company name")).isEmpty()
        assertThat(matches("Name of spouse")).isEmpty()
        assertThat(matches("Employer name")).isEmpty()
        assertThat(matches("Username")).isEmpty()
        assertThat(matches("File name")).isEmpty()
        assertThat(matches("Bank account name")).isEmpty()
    }

    @Test
    fun `an address field asks for the address, and an IP or email address does not`() {
        assertThat(matches("Home address")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("Street")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("HomeAddress")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("Residential address")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("IP address")).isEmpty()
        assertThat(matches("MAC address")).isEmpty()
        assertThat(matches("Web address")).isEmpty()
        assertThat(matches("Email address")).containsExactly(ProfileField.EMAIL)
    }

    @Test
    fun `an email field asks for the email`() {
        assertThat(matches("Email")).containsExactly(ProfileField.EMAIL)
        assertThat(matches("E-mail")).containsExactly(ProfileField.EMAIL)
        assertThat(matches("EmailAddress")).containsExactly(ProfileField.EMAIL)
        assertThat(matches("Mailing address")).containsExactly(ProfileField.ADDRESS)
    }

    @Test
    fun `a phone field asks for the phone, and a fax field does not`() {
        assertThat(matches("Phone")).containsExactly(ProfileField.PHONE)
        assertThat(matches("Mobile phone")).containsExactly(ProfileField.PHONE)
        assertThat(matches("Telephone (daytime)")).containsExactly(ProfileField.PHONE)
        assertThat(matches("Cell")).containsExactly(ProfileField.PHONE)
        assertThat(matches("Fax number")).isEmpty()
        assertThat(matches("Mobile phone, fax")).isEmpty()
    }

    @Test
    fun `a birth date field asks for the date of birth`() {
        assertThat(matches("DOB")).containsExactly(ProfileField.DATE_OF_BIRTH)
        assertThat(matches("Date of birth")).containsExactly(ProfileField.DATE_OF_BIRTH)
        assertThat(matches("DateOfBirth")).containsExactly(ProfileField.DATE_OF_BIRTH)
        assertThat(matches("Birthdate")).containsExactly(ProfileField.DATE_OF_BIRTH)
        assertThat(matches("Date")).isEmpty()
    }

    @Test
    fun `an identity number is matched by the document it names`() {
        assertThat(matches("Passport no.")).containsExactly(ProfileField.PASSPORT_NUMBER)
        assertThat(matches("Passport country")).isEmpty()
        assertThat(matches("Driving licence number")).containsExactly(ProfileField.DRIVING_LICENCE_NUMBER)
        assertThat(matches("Driver's license")).containsExactly(ProfileField.DRIVING_LICENCE_NUMBER)
        assertThat(matches("Licence plate")).isEmpty()
        assertThat(matches("National ID")).containsExactly(ProfileField.NATIONAL_ID_NUMBER)
        assertThat(matches("NRIC")).containsExactly(ProfileField.NATIONAL_ID_NUMBER)
        assertThat(matches("SSN")).containsExactly(ProfileField.TAX_ID_NUMBER)
        assertThat(matches("Tax ID number")).containsExactly(ProfileField.TAX_ID_NUMBER)
    }

    @Test
    fun `text that names nothing in the profile matches nothing`() {
        listOf("", "Total", "Signature", "Amount due", "Page 2", "Notes", "Date signed").forEach { text ->
            assertThat(matches(text)).isEmpty()
        }
    }

    @Test
    fun `a field's name is the strongest source, then its tooltip, then the label beside it`() {
        assertThat(ProfileMatching.suggest(FieldHint(name = "Name"))).containsExactly(
            ProfileSuggestion(ProfileField.FULL_NAME, ProfileMatching.NAME_WEIGHT),
        ).inOrder()
        assertThat(ProfileMatching.suggest(FieldHint(name = "Text1", tooltip = "Your full name", label = "Full name"))).containsExactly(
            ProfileSuggestion(ProfileField.FULL_NAME, ProfileMatching.TOOLTIP_WEIGHT),
        ).inOrder()
        assertThat(ProfileMatching.suggest(FieldHint(label = "Full name"))).containsExactly(
            ProfileSuggestion(ProfileField.FULL_NAME, ProfileMatching.LABEL_WEIGHT),
        ).inOrder()
    }

    @Test
    fun `suggestions are strongest first, and a tie goes in the profile's own order`() {
        val suggestions = ProfileMatching.suggest(FieldHint(name = "Email", label = "Full name"))
        assertThat(suggestions.map { it.field }).containsExactly(ProfileField.EMAIL, ProfileField.FULL_NAME).inOrder()

        val tie = ProfileMatching.suggest(FieldHint(name = "Name address"))
        assertThat(tie.map { it.field }).containsExactly(ProfileField.FULL_NAME, ProfileField.ADDRESS).inOrder()
    }

    @Test
    fun `an entry appears once, with its strongest score`() {
        val suggestions = ProfileMatching.suggest(FieldHint(name = "Email", tooltip = "Email address", label = "Email"))
        assertThat(suggestions).hasSize(1)
        assertThat(suggestions.single().score).isEqualTo(ProfileMatching.NAME_WEIGHT)
    }

    @Test
    fun `a blank field gives no suggestions`() {
        assertThat(ProfileMatching.suggest(FieldHint())).isEmpty()
        assertThat(ProfileMatching.suggest(FieldHint(name = "   ", tooltip = "", label = "\t"))).isEmpty()
    }

    @Test
    fun `words split on punctuation and at a camel case change`() {
        assertThat(ProfileMatching.words("DateOfBirth")).containsExactly("date", "of", "birth").inOrder()
        assertThat(ProfileMatching.words("e-mail")).containsExactly("e", "mail").inOrder()
        assertThat(ProfileMatching.words("Text_1A")).containsExactly("text", "1a").inOrder()
        assertThat(ProfileMatching.words("ID number")).containsExactly("id", "number").inOrder()
        assertThat(ProfileMatching.words("  ")).isEmpty()
    }

    @Test
    fun `a postcode or zip field asks for the postcode`() {
        assertThat(matches("Postcode")).containsExactly(ProfileField.POSTCODE)
        assertThat(matches("Post code")).containsExactly(ProfileField.POSTCODE)
        assertThat(matches("Postal code")).containsExactly(ProfileField.POSTCODE)
        assertThat(matches("ZIP code")).containsExactly(ProfileField.POSTCODE)
        assertThat(matches("PIN code")).containsExactly(ProfileField.POSTCODE)
    }

    @Test
    fun `a postal address still asks for the address, not the postcode`() {
        assertThat(matches("Postal address")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("Postal address")).doesNotContain(ProfileField.POSTCODE)
    }

    @Test
    fun `an IBAN or bank account number field asks for the IBAN`() {
        assertThat(matches("IBAN")).containsExactly(ProfileField.IBAN)
        assertThat(matches("Bank account number")).containsExactly(ProfileField.IBAN)
        assertThat(matches("Your IBAN number")).containsExactly(ProfileField.IBAN)
    }

    @Test
    fun `a field about someone else is offered nothing from the person's own profile`() {
        assertThat(matches("Emergency contact name")).isEmpty()
        assertThat(matches("Emergency contact phone")).isEmpty()
        assertThat(matches("Emergency contact address")).isEmpty()
        assertThat(matches("Employer address")).isEmpty()
        assertThat(matches("Work address")).isEmpty()
        assertThat(matches("Previous address")).isEmpty()
        assertThat(matches("Referee email")).isEmpty()
        assertThat(matches("Child's date of birth")).isEmpty()
        assertThat(matches("Name of school")).isEmpty()
    }

    @Test
    fun `a label about someone else does not add a suggestion to the field's own name`() {
        val suggestions = ProfileMatching.suggest(FieldHint(name = "Phone", label = "Emergency contact"))
        assertThat(suggestions).containsExactly(ProfileSuggestion(ProfileField.PHONE, ProfileMatching.NAME_WEIGHT)).inOrder()
        val employer = ProfileMatching.suggest(FieldHint(name = "Text2", label = "Your employer name"))
        assertThat(employer).isEmpty()
    }

    @Test
    fun `a bank name or a pin number that is not a postcode asks for neither`() {
        assertThat(matches("Bank name")).isEmpty()
        assertThat(matches("PIN number")).isEmpty()
    }

    @Test
    fun `an E-mail address field is offered the email first, and a mail address the postal address`() {
        // "E-mail" splits into e and mail: it is the email, not the postal address that "address" alone would give.
        assertThat(matches("E-mail address")).containsExactly(ProfileField.EMAIL)
        assertThat(matches("EmailAddress")).containsExactly(ProfileField.EMAIL)
        assertThat(ProfileMatching.suggest(FieldHint(name = "E-mail address")).first().field).isEqualTo(ProfileField.EMAIL)
        assertThat(matches("Mailing address")).containsExactly(ProfileField.ADDRESS)
        assertThat(matches("Mail address")).containsExactly(ProfileField.ADDRESS)
    }
}
