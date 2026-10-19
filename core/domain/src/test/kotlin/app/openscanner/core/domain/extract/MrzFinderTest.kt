// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MrzFinderTest {
    private val one = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"
    private val two = "L898902C36UTO7408122F1204159ZE184226B<<<<<10"

    private fun dataPage(vararg zone: String) = ocrPage(
        "PASSPORT PASSEPORT" to 0.05f,
        "Surname ERIKSSON" to 0.05f,
        "Given names ANNA MARIA" to 0.05f,
        "Date of birth 12 AUG 74" to 0.04f,
        *zone.map { it to 0.04f }.toTypedArray(),
    )

    @Test
    fun a_clean_zone_under_a_page_of_words_is_found() {
        val mrz = MrzFinder.find(dataPage(one, two))!!

        assertThat(mrz.surname).isEqualTo("ERIKSSON")
        assertThat(mrz.documentNumber).isEqualTo("L898902C3")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun letters_read_in_place_of_digits_and_digits_in_place_of_letters_are_put_right() {
        // The birth date read with B for 8, the expiry date with O for 0, the country code with a zero.
        val noisy = "L898902C36UT0740B122F12O4159ZE184226B<<<<<10"
        val mrz = MrzFinder.find(dataPage(one, noisy))!!

        assertThat(mrz.nationality).isEqualTo("UTO")
        assertThat(mrz.birthDate).isEqualTo("740812")
        assertThat(mrz.expiryDate).isEqualTo("120415")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun filler_read_as_guillemets_spaces_and_a_run_of_k_is_still_filler() {
        val lineOne = "P<UTOERIKSSON<<ANNA<MARIA" + "KKKKKKKKKKKKKKKKKKK"
        val lineTwo = "L898902C36 UTO7408122F1204159 ZE184226B««««« 10"

        val mrz = MrzFinder.find(dataPage(lineOne, lineTwo))!!

        assertThat(mrz.givenNames).isEqualTo("ANNA MARIA")
        assertThat(mrz.optionalData).isEqualTo("ZE184226B")
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun a_line_that_lost_its_last_character_is_padded_and_its_composite_flagged() {
        val mrz = MrzFinder.find(dataPage(one, two.dropLast(1)))!!

        // The checks before the lost character still match, so the zone is read; the composite cannot, and says so.
        assertThat(mrz.isFlagged("composite")).isTrue()
        assertThat(mrz.isFlagged("documentNumber")).isFalse()
    }

    @Test
    fun a_three_line_card_zone_is_found() {
        val mrz = MrzFinder.find(
            dataPage(
                "I<UTOD231458907<<<<<<<<<<<<<<<",
                "7408122F1204159UTO<<<<<<<<<<<6",
                "ERIKSSON<<ANNA<MARIA<<<<<<<<<<",
            ).lines,
        )!!

        assertThat(mrz.format).isEqualTo(MrzFormat.TD1)
        assertThat(mrz.allValid).isTrue()
    }

    @Test
    fun a_page_of_words_has_no_zone() {
        val page = plainPage(
            "INTERNATIONAL SERVICES AGREEMENT BETWEEN THE PARTIES",
            "EFFECTIVE DATE 2024 TERMINATION NOTICE 30 DAYS",
            "SIGNED BY AUTHORISED REPRESENTATIVES OF BOTH",
        )
        assertThat(MrzFinder.find(page)).isNull()
    }

    @Test
    fun an_empty_page_has_no_zone() {
        assertThat(MrzFinder.find(emptyList())).isNull()
    }
}
