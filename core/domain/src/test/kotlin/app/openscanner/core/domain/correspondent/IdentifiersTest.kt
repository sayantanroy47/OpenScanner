// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IdentifiersTest {
    // The two IBANs printed in the ISO 13616 and national-bank examples; their mod-97 remainder is 1.
    private val germany = "DE89 3704 0044 0532 0130 00"
    private val britain = "GB82 WEST 1234 5698 7654 32"

    @Test
    fun `a well-formed IBAN with a passing mod-97 check is valid`() {
        assertThat(Iban.isValid(germany)).isTrue()
        assertThat(Iban.isValid(britain)).isTrue()
    }

    @Test
    fun `an IBAN with one digit changed fails the check`() {
        assertThat(Iban.isValid("DE89 3704 0044 0532 0130 01")).isFalse()
    }

    @Test
    fun `an IBAN without its check digits or with a wrong shape is refused`() {
        assertThat(Iban.isValid("0532 0130 00")).isFalse()
        assertThat(Iban.isValid("12AB 3704 0044 0532 0130 00")).isFalse()
        assertThat(Iban.isValid("DE89")).isFalse()
    }

    @Test
    fun `spaces and lower case do not change the answer`() {
        assertThat(Iban.isValid("de89370400440532013000")).isTrue()
        assertThat(Iban.normalise(germany)).isEqualTo("DE89370400440532013000")
    }

    @Test
    fun `an IBAN in running text is found, once, without the words around it`() {
        val found = Iban.find("Please pay to $germany by Friday. Thank you.")
        assertThat(found.map { it.value }).containsExactly("DE89370400440532013000")
    }

    @Test
    fun `a word that follows an IBAN on the same line is not taken into it`() {
        val found = Iban.find("IBAN GB82 WEST 1234 5698 7654 32 BY POST")
        assertThat(found.map { it.value }).containsExactly("GB82WEST12345698765432")
    }

    @Test
    fun `a number with no letters at its start is not reported as an IBAN`() {
        assertThat(Iban.find("Order 1234 5678 9012 3456")).isEmpty()
    }

    @Test
    fun `a labelled German VAT number with a correct check digit is found with its kind`() {
        val found = TaxIds.find("Invoice. VAT No: DE136695976 Net 100")
        assertThat(found).containsExactly(FoundTaxId(TaxIdChecks.Kind.GERMAN_VAT, "DE136695976"))
    }

    @Test
    fun `a labelled number with spaces inside it is joined before it is checked`() {
        val found = TaxIds.find("USt-IdNr. DE 136 695 976")
        assertThat(found).containsExactly(FoundTaxId(TaxIdChecks.Kind.GERMAN_VAT, "DE136695976"))
    }

    @Test
    fun `a labelled VAT number printed with dots between its groups is found without them`() {
        val found = TaxIds.find("USt-IdNr. DE 136.695.976")
        assertThat(found).containsExactly(FoundTaxId(TaxIdChecks.Kind.GERMAN_VAT, "DE136695976"))
    }

    @Test
    fun `a labelled UK VAT number is found by its country prefix when its check passes`() {
        val found = TaxIds.find("VAT: GB999999973")
        assertThat(found).containsExactly(FoundTaxId(TaxIdChecks.Kind.GB_VAT, "GB999999973"))
    }

    @Test
    fun `a labelled German VAT number with a wrong check digit is not kept`() {
        assertThat(TaxIds.find("VAT No: DE123456789")).isEmpty()
    }

    @Test
    fun `an EU VAT number of a country with no published check is not kept, because it cannot be verified`() {
        assertThat(TaxIds.find("VAT: AT12345678")).isEmpty()
    }

    @Test
    fun `an Indian GSTIN with its fifteen-character layout is found`() {
        val found = TaxIds.find("GSTIN: 27AAPFU0939F1ZV")
        assertThat(found).containsExactly(FoundTaxId(TaxIdChecks.Kind.INDIAN_GST, "27AAPFU0939F1ZV"))
    }

    @Test
    fun `a US EIN is found only under its label, and is kept without the dash`() {
        assertThat(TaxIds.find("EIN 12-3456789")).containsExactly(FoundTaxId(TaxIdChecks.Kind.US_EIN, "123456789"))
        assertThat(TaxIds.find("Order 12-3456789")).isEmpty()
    }

    @Test
    fun `an EIN whose prefix the IRS does not assign is not kept`() {
        assertThat(TaxIds.find("EIN 07-1234567")).isEmpty()
    }

    @Test
    fun `a number in a tax-ID format but without a label is not a tax ID`() {
        assertThat(TaxIds.find("Reference DE123456789 shipped")).isEmpty()
    }

    @Test
    fun `a labelled value in the wrong format is refused`() {
        assertThat(TaxIds.find("VAT: 12345")).isEmpty()
    }

    @Test
    fun `the correspondent key drops the company word at the end and the punctuation`() {
        assertThat(CorrespondentKey.of("Acme Ltd")).isEqualTo("acme")
        assertThat(CorrespondentKey.of("ACME Limited")).isEqualTo("acme")
        assertThat(CorrespondentKey.of("Acme, Ltd.")).isEqualTo("acme")
        assertThat(CorrespondentKey.of("Evergreen Insurance plc")).isEqualTo("evergreen insurance")
    }

    @Test
    fun `a name that is only a company word keeps it, so it still has a key`() {
        assertThat(CorrespondentKey.of("Ltd")).isEqualTo("ltd")
        assertThat(CorrespondentKey.of("...")).isEmpty()
    }

    @Test
    fun `dotted legal forms match the plain form`() {
        assertThat(CorrespondentKey.of("Acme S.A.S.")).isEqualTo(CorrespondentKey.of("Acme SAS"))
        assertThat(CorrespondentKey.of("Acme S.A.S.")).isEqualTo("acme")
        assertThat(CorrespondentKey.of("Fiat S.p.A.")).isEqualTo("fiat")
    }

    @Test
    fun `diacritics are folded, and the key an earlier build stored is still known`() {
        assertThat(CorrespondentKey.of("Müller GmbH")).isEqualTo(CorrespondentKey.of("Muller GmbH"))
        assertThat(CorrespondentKey.of("Müller GmbH")).isEqualTo("muller")
        assertThat(CorrespondentKey.of("Straße AG")).isEqualTo("strasse")
        // Rows written before the fold carry the unfolded key; the repository looks them up with legacyOf.
        assertThat(CorrespondentKey.legacyOf("Müller GmbH")).isEqualTo("müller")
        assertThat(CorrespondentKey.legacyOf("S.A.S.")).isEqualTo("s a s")
    }
}
