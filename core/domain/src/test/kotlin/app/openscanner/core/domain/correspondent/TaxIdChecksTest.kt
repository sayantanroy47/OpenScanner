// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The check digits of each tax-number format, against numbers whose check is right (the examples the published algorithms are
 * documented with) and numbers with one digit changed, which must fail.
 */
class TaxIdChecksTest {
    // ------------------------------------------------------------------ Germany

    @Test
    fun `a German VAT number with its ISO 7064 check digit right is valid`() {
        assertThat(TaxIdChecks.germanVat("136695976")).isTrue()
    }

    @Test
    fun `a German VAT number with one digit changed is invalid`() {
        assertThat(TaxIdChecks.germanVat("136695977")).isFalse()
        assertThat(TaxIdChecks.germanVat("123456789")).isFalse()
    }

    @Test
    fun `a German VAT number of the wrong length is invalid`() {
        assertThat(TaxIdChecks.germanVat("13669597")).isFalse()
        assertThat(TaxIdChecks.germanVat("1366959760")).isFalse()
    }

    // ------------------------------------------------------------------ France

    @Test
    fun `a French VAT number whose key matches its SIREN is valid`() {
        assertThat(TaxIdChecks.frenchVat("40303265045")).isTrue()
    }

    @Test
    fun `a French VAT number with a wrong key is invalid`() {
        assertThat(TaxIdChecks.frenchVat("41303265045")).isFalse()
    }

    @Test
    fun `a French VAT key with letters is not checked, so it is not valid here`() {
        assertThat(TaxIdChecks.frenchVat("4A303265045")).isFalse()
    }

    // ------------------------------------------------------------------ Italy

    @Test
    fun `an Italian VAT number with its check digit right is valid`() {
        assertThat(TaxIdChecks.italianVat("00743110157")).isTrue()
    }

    @Test
    fun `an Italian VAT number with its check digit wrong is invalid`() {
        assertThat(TaxIdChecks.italianVat("00743110158")).isFalse()
        assertThat(TaxIdChecks.italianVat("0074311015")).isFalse()
    }

    // ------------------------------------------------------------------ Spain

    @Test
    fun `a Spanish company number with its digit control right is valid`() {
        assertThat(TaxIdChecks.spanishCif("A58818501")).isTrue()
    }

    @Test
    fun `a Spanish company number with its control wrong is invalid`() {
        assertThat(TaxIdChecks.spanishCif("A58818502")).isFalse()
    }

    @Test
    fun `a Spanish organisation type that takes a letter as its control must have that letter`() {
        // Type P takes a letter: for the digits 4000000 the control digit is 2, and the letter at index 2 of "JABCDEFGHI" is B.
        assertThat(TaxIdChecks.spanishCif("P40000000")).isFalse()
        assertThat(TaxIdChecks.spanishCif("P4000000B")).isTrue()
    }

    @Test
    fun `a Spanish type K takes a letter control, and a digit there is not valid`() {
        // K is in the letter set. For the digits 1234567 the control digit is 4, and the letter at index 4 of "JABCDEFGHI" is D.
        assertThat(TaxIdChecks.spanishCif("K1234567D")).isTrue()
        assertThat(TaxIdChecks.spanishCif("K12345674")).isFalse()
    }

    @Test
    fun `a Spanish type with either control accepts the digit or the letter`() {
        // J is not in the letter set and not in the digit set, so either control passes.
        assertThat(TaxIdChecks.spanishCif("J12345674")).isTrue()
        assertThat(TaxIdChecks.spanishCif("J1234567D")).isTrue()
        assertThat(TaxIdChecks.spanishCif("J1234567A")).isFalse()
    }

    // ------------------------------------------------------------------ Netherlands

    @Test
    fun `a Dutch VAT number whose RSIN passes the eleven-test is valid`() {
        assertThat(TaxIdChecks.dutchVat("004495445B01")).isTrue()
    }

    @Test
    fun `a Dutch VAT number whose RSIN fails the eleven-test is invalid`() {
        assertThat(TaxIdChecks.dutchVat("004495446B01")).isFalse()
    }

    // ------------------------------------------------------------------ Belgium

    @Test
    fun `a Belgian VAT number whose last two digits are 97 minus the first eight is valid`() {
        assertThat(TaxIdChecks.belgianVat("0403170701")).isTrue()
    }

    @Test
    fun `a Belgian VAT number with the wrong check is invalid`() {
        assertThat(TaxIdChecks.belgianVat("0403170702")).isFalse()
        assertThat(TaxIdChecks.belgianVat("2403170701")).isFalse()
    }

    // ------------------------------------------------------------------ United Kingdom

    @Test
    fun `a UK VAT number whose weighted sum is a multiple of 97 is valid`() {
        assertThat(TaxIdChecks.ukVat("999999973")).isTrue()
    }

    @Test
    fun `a UK VAT number whose weighted sum is not a multiple of 97 is invalid`() {
        assertThat(TaxIdChecks.ukVat("999999974")).isFalse()
    }

    @Test
    fun `a UK number that passes the 9755 test, where 55 is taken off the total, is valid`() {
        // The total is 315 + 31 = 346; 346 - 55 = 291 = 3 x 97. The standard test fails on it (346 mod 97 = 55).
        assertThat(TaxIdChecks.ukVat9755("999999931")).isTrue()
        assertThat(TaxIdChecks.ukVatStandard("999999931")).isFalse()
        assertThat(TaxIdChecks.ukVat("999999931")).isTrue()
    }

    @Test
    fun `a UK number that fails both the standard test and the 9755 test is invalid`() {
        // 315 + 74 - 55 = 334, and 334 mod 97 = 43.
        assertThat(TaxIdChecks.ukVat9755("999999974")).isFalse()
        assertThat(TaxIdChecks.ukVat("999999974")).isFalse()
    }

    @Test
    fun `the 9755 test works on the same digits and rejects a number of the wrong length`() {
        assertThat(TaxIdChecks.ukVat9755("99999993")).isFalse()
        assertThat(TaxIdChecks.ukVat9755("9999999310")).isFalse()
    }

    @Test
    fun `the UK check is applied through the country prefix, to the 9755 number as well`() {
        assertThat(TaxIdChecks.vat("GB999999931")).isEqualTo(TaxIdChecks.Kind.GB_VAT)
    }

    @Test
    fun `the UK check is applied through the country prefix`() {
        assertThat(TaxIdChecks.vat("GB999999973")).isEqualTo(TaxIdChecks.Kind.GB_VAT)
        assertThat(TaxIdChecks.vat("GB999999974")).isNull()
    }

    @Test
    fun `the country prefix picks the check, so a German number is never read as a UK one`() {
        assertThat(TaxIdChecks.vat("DE136695976")).isEqualTo(TaxIdChecks.Kind.GERMAN_VAT)
        assertThat(TaxIdChecks.vat("DE136695977")).isNull()
    }

    @Test
    fun `a country without a check here is not recognised at all`() {
        assertThat(TaxIdChecks.vat("AT12345678")).isNull()
        assertThat(TaxIdChecks.vat("SE123456789012")).isNull()
    }

    // ------------------------------------------------------------------ India

    @Test
    fun `a GSTIN whose mod-36 check character is right is valid`() {
        assertThat(TaxIdChecks.gstin("27AAPFU0939F1ZV")).isTrue()
    }

    @Test
    fun `a GSTIN with its check character changed is invalid`() {
        assertThat(TaxIdChecks.gstin("27AAPFU0939F1ZW")).isFalse()
    }

    @Test
    fun `a GSTIN with a digit in the fourteenth position changed is invalid`() {
        assertThat(TaxIdChecks.gstin("27AAPFU0938F1ZV")).isFalse()
    }

    // ------------------------------------------------------------------ United States

    @Test
    fun `an EIN with an assigned campus prefix is valid`() {
        assertThat(TaxIdChecks.usEinPrefixValid("123456789")).isTrue()
        assertThat(TaxIdChecks.usEinPrefixValid("889999999")).isTrue()
    }

    @Test
    fun `an EIN with a prefix the IRS does not assign is invalid`() {
        assertThat(TaxIdChecks.usEinPrefixValid("007654321")).isFalse()
        assertThat(TaxIdChecks.usEinPrefixValid("079999999")).isFalse()
        assertThat(TaxIdChecks.usEinPrefixValid("899999999")).isFalse()
        assertThat(TaxIdChecks.usEinPrefixValid("969999999")).isFalse()
    }

    @Test
    fun `an EIN of the wrong length is invalid`() {
        assertThat(TaxIdChecks.usEinPrefixValid("12345678")).isFalse()
    }
}
