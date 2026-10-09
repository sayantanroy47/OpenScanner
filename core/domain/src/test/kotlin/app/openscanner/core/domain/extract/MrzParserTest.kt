// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The specimens are the ones ICAO Doc 9303 prints for each layout (Parts 4, 5 and 6): Anna Maria Eriksson of Utopia. */
class MrzParserTest {
    private val td3 = listOf(
        "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
        "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
    )
    private val td2 = listOf(
        "I<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<",
        "D231458907UTO7408122F1204159<<<<<<<6",
    )
    private val td1 = listOf(
        "I<UTOD231458907<<<<<<<<<<<<<<<",
        "7408122F1204159UTO<<<<<<<<<<<6",
        "ERIKSSON<<ANNA<MARIA<<<<<<<<<<",
    )

    @Test
    fun the_passport_specimen_reads_and_every_check_digit_matches() {
        val mrz = MrzParser.parse(td3)!!

        assertThat(mrz.format).isEqualTo(MrzFormat.TD3)
        assertThat(mrz.documentCode).isEqualTo("P")
        assertThat(mrz.issuingState).isEqualTo("UTO")
        assertThat(mrz.surname).isEqualTo("ERIKSSON")
        assertThat(mrz.givenNames).isEqualTo("ANNA MARIA")
        assertThat(mrz.documentNumber).isEqualTo("L898902C3")
        assertThat(mrz.nationality).isEqualTo("UTO")
        assertThat(mrz.birthDate).isEqualTo("740812")
        assertThat(mrz.sex).isEqualTo("F")
        assertThat(mrz.expiryDate).isEqualTo("120415")
        assertThat(mrz.optionalData).isEqualTo("ZE184226B")
        assertThat(mrz.checks.map { it.name })
            .containsExactly("documentNumber", "birthDate", "expiryDate", "personalNumber", "composite")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun the_two_line_card_specimen_reads_and_every_check_digit_matches() {
        val mrz = MrzParser.parse(td2)!!

        assertThat(mrz.format).isEqualTo(MrzFormat.TD2)
        assertThat(mrz.documentCode).isEqualTo("I")
        assertThat(mrz.surname).isEqualTo("ERIKSSON")
        assertThat(mrz.givenNames).isEqualTo("ANNA MARIA")
        assertThat(mrz.documentNumber).isEqualTo("D23145890")
        assertThat(mrz.birthDate).isEqualTo("740812")
        assertThat(mrz.expiryDate).isEqualTo("120415")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun the_three_line_card_specimen_reads_and_every_check_digit_matches() {
        val mrz = MrzParser.parse(td1)!!

        assertThat(mrz.format).isEqualTo(MrzFormat.TD1)
        assertThat(mrz.documentNumber).isEqualTo("D23145890")
        assertThat(mrz.nationality).isEqualTo("UTO")
        assertThat(mrz.sex).isEqualTo("F")
        assertThat(mrz.birthDate).isEqualTo("740812")
        assertThat(mrz.expiryDate).isEqualTo("120415")
        assertThat(mrz.surname).isEqualTo("ERIKSSON")
        assertThat(mrz.givenNames).isEqualTo("ANNA MARIA")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun a_wrong_digit_is_flagged_on_the_field_it_guards_and_on_the_composite() {
        // The year of birth, 74 to 75: the birth-date check and the composite both fail, and nothing else does.
        val wrong = listOf(td3[0], td3[1].replaceRange(13, 15, "75"))

        val mrz = MrzParser.parse(wrong)!!

        assertThat(mrz.allValid).isFalse()
        assertThat(mrz.invalid.map { it.name }).containsExactly("birthDate", "composite")
        assertThat(mrz.isFlagged("birthDate")).isTrue()
        assertThat(mrz.isFlagged("documentNumber")).isFalse()
        // The value is kept as read: a flagged field is shown, not silently corrected.
        assertThat(mrz.birthDate).isEqualTo("750812")
    }

    @Test
    fun the_check_digit_follows_the_weights_7_3_1() {
        // ICAO's worked example: document number 520727 has check digit 3.
        assertThat(MrzParser.checkDigit("520727")).isEqualTo(3)
        assertThat(MrzParser.checkDigit("L898902C3")).isEqualTo(6)
        assertThat(MrzParser.checkDigit("<<<<<<<<<")).isEqualTo(0)
        assertThat(MrzParser.checkDigit("AB-12")).isNull()
    }

    @Test
    fun an_empty_personal_number_may_have_a_filler_check_digit() {
        val body = "L898902C36UTO7408122F1204159" + "<".repeat(14) + "<"
        val composite = MrzParser.checkDigit(body.substring(0, 10) + body.substring(13, 20) + body.substring(21, 43))!!
        val mrz = MrzParser.parse(listOf(td3[0], body + composite))!!

        assertThat(mrz.checks.first { it.name == "personalNumber" }.valid).isTrue()
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun lines_of_the_wrong_shape_are_not_a_zone() {
        assertThat(MrzParser.parse(listOf(td3[0]))).isNull()
        assertThat(MrzParser.parse(listOf(td3[0], td3[1].dropLast(1)))).isNull()
        assertThat(MrzParser.parse(emptyList())).isNull()
    }

    @Test
    fun an_unknown_sex_marker_is_x() {
        val line2 = td3[1].replaceRange(20, 21, "<")
        assertThat(MrzParser.parse(listOf(td3[0], line2))!!.sex).isEqualTo("X")
    }

    @Test
    fun a_two_digit_year_is_put_in_the_century_that_makes_sense() {
        assertThat(MrzDates.format("740812", MrzDates.Kind.BIRTH, currentYear = 2026)).isEqualTo("1974-08-12")
        assertThat(MrzDates.format("250101", MrzDates.Kind.BIRTH, currentYear = 2026)).isEqualTo("2025-01-01")
        assertThat(MrzDates.format("270101", MrzDates.Kind.BIRTH, currentYear = 2026)).isEqualTo("1927-01-01")
        assertThat(MrzDates.format("120415", MrzDates.Kind.EXPIRY, currentYear = 2026)).isEqualTo("2012-04-15")
        assertThat(MrzDates.format("350415", MrzDates.Kind.EXPIRY, currentYear = 2026)).isEqualTo("2035-04-15")
        assertThat(MrzDates.format("74081", MrzDates.Kind.BIRTH)).isEmpty()
    }
}
