// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.domain.extract.ScanTextExtractor
import app.openscanner.core.domain.extract.ScanTextFields
import app.openscanner.engine.pdf.forms.ProfileField
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScanProfileEntriesTest {
    @Test
    fun `each value the scan text gives is an entry under its profile field, in the order the profile lists them`() {
        val read = ScanTextFields(
            fullName = "Jane Doe",
            firstName = "Jane",
            lastName = "Doe",
            email = "jane@example.com",
            phone = "07700 900123",
            dateOfBirth = "12/03/1990",
            address = "12 High Street, London",
            postcode = "SW1A 2AA",
            iban = "GB82WEST12345698765432",
        )
        assertThat(read.profileEntries().map { it.first.name }).containsExactly(
            "FULL_NAME",
            "FIRST_NAME",
            "LAST_NAME",
            "ADDRESS",
            "EMAIL",
            "PHONE",
            "DATE_OF_BIRTH",
            "POSTCODE",
            "IBAN",
        ).inOrder()
    }

    @Test
    fun `a value the scan text does not hold is left out`() {
        assertThat(ScanTextFields(email = "a@example.co").profileEntries()).containsExactly(ProfileField.EMAIL to "a@example.co")
    }

    @Test
    fun `a scan whose text holds nothing gives no entries`() {
        assertThat(ScanTextFields().profileEntries()).isEmpty()
    }

    @Test
    fun `a scan's text read by the rules gives the entries of the values it holds`() {
        val entries = ScanTextExtractor.extract("Name: Jane Doe\nEmail: jane@example.com\nPostcode: SW1A 2AA").profileEntries().toMap()
        assertThat(entries[ProfileField.FULL_NAME]).isEqualTo("Jane Doe")
        assertThat(entries[ProfileField.EMAIL]).isEqualTo("jane@example.com")
        assertThat(entries[ProfileField.POSTCODE]).isEqualTo("SW1A 2AA")
        assertThat(entries).doesNotContainKey(ProfileField.IBAN)
    }
}
