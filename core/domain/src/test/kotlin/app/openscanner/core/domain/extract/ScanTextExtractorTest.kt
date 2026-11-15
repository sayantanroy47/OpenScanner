// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScanTextExtractorTest {
    private fun extract(text: String): ScanTextFields = ScanTextExtractor.extract(text)

    // ---- names -----------------------------------------------------------------------------------------------------

    @Test
    fun `a name label gives the full name and its first and last word`() {
        val found = extract("Name: Jane Doe")
        assertThat(found.fullName).isEqualTo("Jane Doe")
        assertThat(found.firstName).isEqualTo("Jane")
        assertThat(found.lastName).isEqualTo("Doe")
    }

    @Test
    fun `a full name label gives the full name`() {
        assertThat(extract("Full name: Jane Doe").fullName).isEqualTo("Jane Doe")
    }

    @Test
    fun `a your name label gives the full name`() {
        assertThat(extract("Your name: Jane Doe").fullName).isEqualTo("Jane Doe")
    }

    @Test
    fun `a middle name stays in the full name and the first and last word are kept`() {
        val found = extract("Name: Mary Ann Smith")
        assertThat(found.fullName).isEqualTo("Mary Ann Smith")
        assertThat(found.firstName).isEqualTo("Mary")
        assertThat(found.lastName).isEqualTo("Smith")
    }

    @Test
    fun `a first name label and a last name label give the two parts and no full name`() {
        val found = extract("First name: Jane\nLast name: Doe")
        assertThat(found.firstName).isEqualTo("Jane")
        assertThat(found.lastName).isEqualTo("Doe")
        assertThat(found.fullName).isNull()
    }

    @Test
    fun `a given name label gives the first name`() {
        assertThat(extract("Given name: Jane").firstName).isEqualTo("Jane")
    }

    @Test
    fun `a surname or family name label gives the last name`() {
        assertThat(extract("Surname: Doe").lastName).isEqualTo("Doe")
        assertThat(extract("Family name: Doe").lastName).isEqualTo("Doe")
    }

    @Test
    fun `a name that starts with a title gives the full name and no first or last name`() {
        val found = extract("Name: Dr. J. R. Smith-Jones")
        assertThat(found.fullName).isEqualTo("Dr. J. R. Smith-Jones")
        assertThat(found.firstName).isNull()
        assertThat(found.lastName).isNull()
    }

    @Test
    fun `a company name or a bank name is not a person's name`() {
        assertThat(extract("Company name: Acme Holdings Ltd").fullName).isNull()
        assertThat(extract("Bank name: Example Bank").fullName).isNull()
        assertThat(extract("Username: jdoe").fullName).isNull()
    }

    @Test
    fun `a name value with digits or an address in it is not a name`() {
        assertThat(extract("Name: jane 42").fullName).isNull()
        assertThat(extract("Name: jane@example.com").fullName).isNull()
    }

    @Test
    fun `a name is cut at a comma so the rest of the line is not read as the name`() {
        assertThat(extract("Name: Jane Doe, born in Leeds").fullName).isEqualTo("Jane Doe")
    }

    @Test
    fun `a name label with no value gives nothing`() {
        assertThat(extract("Name:").fullName).isNull()
        assertThat(extract("Name:    ").fullName).isNull()
    }

    @Test
    fun `a single word after a name label is a name with no first or last word`() {
        val found = extract("Name: Jane")
        assertThat(found.fullName).isEqualTo("Jane")
        assertThat(found.firstName).isNull()
        assertThat(found.lastName).isNull()
    }

    // ---- email and phone -------------------------------------------------------------------------------------------

    @Test
    fun `an e-mail address is found in the text`() {
        assertThat(extract("Email: jane.doe@example.com").email).isEqualTo("jane.doe@example.com")
    }

    @Test
    fun `the first e-mail address is the one suggested`() {
        assertThat(extract("a@example.co, c@example.org").email).isEqualTo("a@example.co")
    }

    @Test
    fun `no e-mail address gives null`() {
        assertThat(extract("Name: Jane Doe").email).isNull()
    }

    @Test
    fun `an international phone number is found with its plus and spaces`() {
        assertThat(extract("Tel: +44 20 7946 0958").phone).isEqualTo("+44 20 7946 0958")
    }

    @Test
    fun `a mobile number is found`() {
        assertThat(extract("Mobile: 07700 900123").phone).isEqualTo("07700 900123")
    }

    @Test
    fun `a date is not read as a phone number`() {
        assertThat(extract("Date of birth: 1990-03-12").phone).isNull()
        assertThat(extract("DOB: 12/03/1990").phone).isNull()
    }

    @Test
    fun `a short run of digits is not a phone number`() {
        assertThat(extract("Ref 12345").phone).isNull()
    }

    // ---- date of birth ---------------------------------------------------------------------------------------------

    @Test
    fun `a day-first date after a date of birth label is the date as printed`() {
        assertThat(extract("Date of birth: 12/03/1990").dateOfBirth).isEqualTo("12/03/1990")
    }

    @Test
    fun `an ISO date after a DOB label is the date as printed`() {
        assertThat(extract("DOB: 1990-03-12").dateOfBirth).isEqualTo("1990-03-12")
    }

    @Test
    fun `a written day and month after a born label is the date as printed`() {
        assertThat(extract("Born: 12 March 1990").dateOfBirth).isEqualTo("12 March 1990")
    }

    @Test
    fun `a written month before the day is a date of birth`() {
        assertThat(extract("Date of birth: March 12, 1990").dateOfBirth).isEqualTo("March 12, 1990")
    }

    @Test
    fun `a date with a month or a day out of range is not a date of birth`() {
        assertThat(extract("Date of birth: 45/13/1990").dateOfBirth).isNull()
        assertThat(extract("Date of birth: 00/00/1990").dateOfBirth).isNull()
    }

    @Test
    fun `born with a place and no date gives no date of birth`() {
        assertThat(extract("Born in London").dateOfBirth).isNull()
    }

    @Test
    fun `a date with no label is not a date of birth`() {
        assertThat(extract("Issued 12/03/1990").dateOfBirth).isNull()
    }

    @Test
    fun `a written date in another language after a born label is the date as printed`() {
        assertThat(extract("Born: 12. März 1990").dateOfBirth).isEqualTo("12. März 1990")
        assertThat(extract("Date of birth: 12 de enero de 1990").dateOfBirth).isEqualTo("12 de enero de 1990")
    }

    @Test
    fun `a date of birth in the future is not read`() {
        assertThat(extract("Date of birth: 12/03/2099").dateOfBirth).isNull()
    }

    // ---- postcode --------------------------------------------------------------------------------------------------

    @Test
    fun `a UK postcode after a postcode label is written in capitals with its space`() {
        assertThat(extract("Postcode: SW1A 1AA").postcode).isEqualTo("SW1A 1AA")
        assertThat(extract("postcode: sw1a1aa").postcode).isEqualTo("SW1A 1AA")
    }

    @Test
    fun `a US zip code after a zip label is the code as printed`() {
        assertThat(extract("ZIP code: 90210").postcode).isEqualTo("90210")
        assertThat(extract("Zip: 90210-1234").postcode).isEqualTo("90210-1234")
    }

    @Test
    fun `a PIN code after its label is the code`() {
        assertThat(extract("PIN code: 560001").postcode).isEqualTo("560001")
    }

    @Test
    fun `a UK postcode written in capitals is found without a label`() {
        assertThat(extract("Office\n10 Downing Street\nLondon SW1A 2AA").postcode).isEqualTo("SW1A 2AA")
    }

    @Test
    fun `a postcode label with no digits gives nothing`() {
        assertThat(extract("Postcode: unknown").postcode).isNull()
    }

    @Test
    fun `a postal address is an address and not a postcode`() {
        assertThat(extract("Postal address: 12 High Street").postcode).isNull()
    }

    // ---- IBAN ------------------------------------------------------------------------------------------------------

    @Test
    fun `an IBAN whose check digits pass is found without its spaces`() {
        assertThat(extract("IBAN: GB82 WEST 1234 5698 7654 32").iban).isEqualTo("GB82WEST12345698765432")
        assertThat(extract("Pay to DE89 3704 0044 0532 0130 00 today").iban).isEqualTo("DE89370400440532013000")
    }

    @Test
    fun `an IBAN whose check digits fail is not an IBAN`() {
        assertThat(extract("IBAN: GB00 WEST 1234 5698 7654 32").iban).isNull()
    }

    @Test
    fun `text with no IBAN gives no IBAN`() {
        assertThat(extract("Account 12345678").iban).isNull()
    }

    // ---- address ---------------------------------------------------------------------------------------------------

    @Test
    fun `an address label gives the line after it and the line under it when that has a postcode`() {
        assertThat(extract("Address: 12 High Street, London\nSW1A 2AA").address).isEqualTo("12 High Street, London, SW1A 2AA")
    }

    @Test
    fun `an address label alone takes the line under it`() {
        assertThat(extract("Address:\n12 High Street").address).isEqualTo("12 High Street")
    }

    @Test
    fun `a home or postal address label is an address`() {
        assertThat(extract("Home address: 1 Main Rd, Springfield, 62704").address).isEqualTo("1 Main Rd, Springfield, 62704")
    }

    @Test
    fun `an e-mail or an IP address is not a postal address`() {
        assertThat(extract("Email address: jane@example.com").address).isNull()
        assertThat(extract("IP address: 10.0.0.1").address).isNull()
    }

    @Test
    fun `a line under an address that is a label or a phone is not part of it`() {
        assertThat(extract("Address: 12 High Street\nDate of birth: 12/03/1990").address).isEqualTo("12 High Street")
        assertThat(extract("Address: 12 High Street\n+44 20 7946 0958").address).isEqualTo("12 High Street")
    }

    // ---- whole texts -----------------------------------------------------------------------------------------------

    @Test
    fun `a form-like text yields each of its values`() {
        val found = extract(
            """
            Name: Jane Doe
            Date of birth: 12/03/1990
            Email: jane.doe@example.com
            Mobile: 07700 900123
            Address: 12 High Street, London
            SW1A 2AA
            IBAN: GB82 WEST 1234 5698 7654 32
            """.trimIndent(),
        )
        assertThat(found.fullName).isEqualTo("Jane Doe")
        assertThat(found.firstName).isEqualTo("Jane")
        assertThat(found.lastName).isEqualTo("Doe")
        assertThat(found.dateOfBirth).isEqualTo("12/03/1990")
        assertThat(found.email).isEqualTo("jane.doe@example.com")
        assertThat(found.phone).isEqualTo("07700 900123")
        assertThat(found.address).isEqualTo("12 High Street, London, SW1A 2AA")
        assertThat(found.iban).isEqualTo("GB82WEST12345698765432")
    }

    @Test
    fun `empty text yields nothing`() {
        assertThat(extract("")).isEqualTo(ScanTextFields())
        assertThat(extract("   \n  \n")).isEqualTo(ScanTextFields())
    }

    @Test
    fun `text with no labels and no shapes yields nothing`() {
        assertThat(extract("The quick brown fox jumps over the lazy dog.")).isEqualTo(ScanTextFields())
    }
}
