// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pii

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.time.LocalDate

class PiiDetectorTest {
    private val today = LocalDate.of(2026, 10, 17)

    private fun detect(vararg lines: String): List<PiiFinding> =
        PiiDetector.detect(pageIndex = 0, page = pageOf(lines.toList()), today = today)

    private fun kindsOf(vararg lines: String): List<PiiKind> = detect(*lines).map { it.kind }

    // ---------------------------------------------------------------- per kind

    @Test
    fun an_email_address_is_found_with_its_box() {
        val findings = detect("Email john.doe@example.com for the invoice")

        assertThat(findings.map { it.kind }).containsExactly(PiiKind.EMAIL)
        val region = findings.single().regions.single()
        // The address is the second word, whose box starts at 0.115 and ends at 0.175 on a line 0.05 down.
        assertThat(region.isValid).isTrue()
        assertThat(region.left).isLessThan(0.115f)
        assertThat(region.right).isGreaterThan(0.175f)
        assertThat(region.top).isLessThan(0.05f)
        assertThat(region.bottom).isGreaterThan(0.08f)
    }

    @Test
    fun a_phone_with_a_plus_sign_is_found() {
        assertThat(kindsOf("Tel: +44 20 7946 0958")).containsExactly(PiiKind.PHONE)
    }

    @Test
    fun a_phone_on_a_line_that_calls_it_a_phone_is_found_without_a_plus_sign() {
        assertThat(kindsOf("Mobile 9876543210")).containsExactly(PiiKind.PHONE)
    }

    @Test
    fun a_grouped_american_phone_number_is_found_without_a_keyword() {
        assertThat(kindsOf("Call 555-123-4567 after noon")).containsExactly(PiiKind.PHONE)
    }

    @Test
    fun a_date_on_a_birth_line_is_a_date_of_birth() {
        assertThat(kindsOf("DOB: 14/08/1990")).containsExactly(PiiKind.DATE_OF_BIRTH)
        assertThat(kindsOf("Date of birth 1990-08-14")).containsExactly(PiiKind.DATE_OF_BIRTH)
        assertThat(kindsOf("Birth date: 5 Jan 1992")).containsExactly(PiiKind.DATE_OF_BIRTH)
    }

    @Test
    fun a_written_birth_date_with_a_full_stop_after_its_day_is_a_date_of_birth() {
        assertThat(kindsOf("Date of birth: 12. März 1990")).containsExactly(PiiKind.DATE_OF_BIRTH)
        assertThat(kindsOf("DOB: 3. April 1985")).containsExactly(PiiKind.DATE_OF_BIRTH)
    }

    @Test
    fun a_birth_date_is_found_when_its_label_is_on_the_line_above_or_below() {
        assertThat(kindsOf("Date of birth", "14/08/1990")).containsExactly(PiiKind.DATE_OF_BIRTH)
        assertThat(kindsOf("14/08/1990", "DOB")).containsExactly(PiiKind.DATE_OF_BIRTH)
    }

    @Test
    fun a_luhn_valid_card_number_is_found_as_one_word_or_in_groups() {
        assertThat(kindsOf("Visa 4111111111111111 exp 12/27")).containsExactly(PiiKind.CARD_NUMBER)
        assertThat(kindsOf("Card 4111 1111 1111 1111")).containsExactly(PiiKind.CARD_NUMBER)
        assertThat(kindsOf("Mastercard 5555 5555 5555 4444")).containsExactly(PiiKind.CARD_NUMBER)
        assertThat(kindsOf("Amex 378282246310005")).containsExactly(PiiKind.CARD_NUMBER)
    }

    @Test
    fun a_card_keeps_only_its_last_four_digits_as_the_hint() {
        val finding = detect("Card 4111 1111 1111 1111").single()
        assertThat(finding.last4).isEqualTo("1111")
    }

    @Test
    fun an_iban_with_valid_mod_97_is_found_in_groups() {
        val finding = detect("IBAN GB82 WEST 1234 5698 7654 32").single()

        assertThat(finding.kind).isEqualTo(PiiKind.IBAN)
        assertThat(finding.last4).isEqualTo("5432")
    }

    @Test
    fun an_iban_is_found_as_one_word_and_is_not_extended_by_the_words_after_it() {
        assertThat(kindsOf("NL91ABNA0417164300 Thanks")).containsExactly(PiiKind.IBAN)
        assertThat(kindsOf("DE89 3704 0044 0532 0130 00 Total")).containsExactly(PiiKind.IBAN)
    }

    @Test
    fun an_aadhaar_number_is_found_when_the_page_says_aadhaar() {
        assertThat(kindsOf("Aadhaar 2345 6789 0124")).containsExactly(PiiKind.AADHAAR)
        assertThat(kindsOf("Aadhaar card", "2345 6789 0124")).containsExactly(PiiKind.AADHAAR)
    }

    @Test
    fun a_twelve_digit_number_is_not_an_aadhaar_number_on_a_page_that_never_says_so() {
        assertThat(kindsOf("Invoice 2024 0012 3456")).isEmpty()
    }

    @Test
    fun an_indian_pan_with_a_holder_type_is_found() {
        assertThat(kindsOf("ID ABCPE1234F")).containsExactly(PiiKind.INDIAN_PAN)
    }

    @Test
    fun a_us_ssn_in_the_standard_dashed_form_is_found() {
        assertThat(kindsOf("SSN 123-45-6789")).containsExactly(PiiKind.US_SSN)
    }

    @Test
    fun a_passport_zone_with_matching_check_digits_is_found_as_one_zone() {
        val findings = detect(
            "PASSPORT PASSEPORT",
            "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
            "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
        )

        assertThat(findings.map { it.kind }).containsExactly(PiiKind.PASSPORT_ZONE)
        assertThat(findings.single().regions).hasSize(2)
        assertThat(findings.single().last4).isEqualTo("02C3")
    }

    @Test
    fun a_zone_whose_check_digits_are_wrong_is_not_reported_as_a_passport() {
        // The birth date's check digit is wrong: a misread is not a passport, so it is not reported as one.
        val findings = detect(
            "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
            "L898902C36UTO7408129F1204159ZE184226B<<<<<10",
        )

        assertThat(findings.none { it.kind == PiiKind.PASSPORT_ZONE }).isTrue()
    }

    @Test
    fun a_passport_zone_with_a_line_that_has_no_box_is_reported_flagged_as_unmaskable() {
        val page = pageOf(
            listOf(
                "PASSPORT PASSEPORT",
                "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
                "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
            ),
        )
        // The second zone line has words the recogniser gave no usable box for.
        val unboxed = page.lines[2].copy(
            words = page.lines[2].words.map { word -> word.copy(corners = List(4) { Point(0f, 0f) }) },
        )
        val findings = PiiDetector.detect(0, page.copy(lines = page.lines.take(2) + unboxed), today)

        val zone = findings.single { it.kind == PiiKind.PASSPORT_ZONE }
        assertThat(zone.unmaskable).isTrue()
    }

    // ---------------------------------------------------------------- refusals

    @Test
    fun a_card_shaped_order_reference_that_fails_luhn_is_not_reported() {
        assertThat(kindsOf("Order 4111111111111112")).isEmpty()
        assertThat(kindsOf("Visa 4111 1111 1111 1113")).isEmpty()
    }

    @Test
    fun a_thirteen_digit_product_barcode_that_passes_luhn_is_not_a_card() {
        // About one EAN-13 in ten passes Luhn by chance (measured over valid codes, A12d-002).
        assertThat(kindsOf("EAN 4000000000006")).isEmpty()
        assertThat(kindsOf("Item 4000000000006 2.50")).isEmpty()
    }

    @Test
    fun a_card_number_with_no_known_prefix_is_not_reported_even_if_luhn_holds() {
        assertThat(kindsOf("Serial 9999 0000 1111 2222")).isEmpty()
    }

    @Test
    fun an_iban_with_wrong_check_digits_is_not_reported() {
        assertThat(kindsOf("IBAN GB83 WEST 1234 5698 7654 32")).isEmpty()
    }

    @Test
    fun a_date_without_a_birth_word_beside_it_is_left_alone() {
        assertThat(kindsOf("Due date 14/08/2024")).isEmpty()
        assertThat(kindsOf("Birth certificate issued 12/05/2020")).isEmpty()
    }

    @Test
    fun an_impossible_or_future_birth_date_is_not_reported() {
        assertThat(kindsOf("Date of birth: 31/02/1990")).isEmpty()
        assertThat(kindsOf("DOB 14/08/2099")).isEmpty()
    }

    @Test
    fun a_ten_digit_order_number_is_not_a_phone_without_a_keyword_or_a_plus() {
        assertThat(kindsOf("Order 9876543210")).isEmpty()
    }

    @Test
    fun a_short_digit_run_is_not_a_phone() {
        assertThat(kindsOf("Tel 0800 123")).isEmpty()
    }

    @Test
    fun an_ssn_outside_the_published_ranges_is_not_reported() {
        assertThat(kindsOf("SSN 000-45-6789")).isEmpty()
        assertThat(kindsOf("SSN 987-45-6789")).isEmpty()
    }

    @Test
    fun a_domain_without_a_dotted_top_level_name_is_not_an_email() {
        assertThat(kindsOf("user@localhost")).isEmpty()
    }

    @Test
    fun a_pan_whose_holder_letter_is_wrong_is_not_reported() {
        assertThat(kindsOf("PAN ABCXE1234F")).isEmpty()
    }

    @Test
    fun an_iban_with_check_digits_of_zero_zero_is_refused() {
        assertThat(kindsOf("IBAN GB00 WEST 1234 5698 7654 32")).isEmpty()
    }

    @Test
    fun a_reference_number_is_not_a_phone_or_a_card() {
        assertThat(kindsOf("Reference 1234 5678 9012 3456 7890")).isEmpty()
        assertThat(kindsOf("Ref 123456789012")).isEmpty()
    }

    // ---------------------------------------------------------------- postal addresses (A3-015)

    @Test
    fun a_street_with_its_house_number_is_a_postal_address() {
        assertThat(kindsOf("Ship to 221B Baker Street")).containsExactly(PiiKind.POSTAL_ADDRESS)
        assertThat(kindsOf("Lieferadresse Hauptstraße 5")).containsExactly(PiiKind.POSTAL_ADDRESS)
    }

    @Test
    fun postcodes_in_their_own_country_shape_are_found_alone() {
        assertThat(kindsOf("London SW1A 1AA")).containsExactly(PiiKind.POSTAL_ADDRESS)
        assertThat(kindsOf("Manchester M1 1AE")).containsExactly(PiiKind.POSTAL_ADDRESS)
        assertThat(kindsOf("Ottawa ON K1A 0B1")).containsExactly(PiiKind.POSTAL_ADDRESS)
        assertThat(kindsOf("Austin, TX 78701-1234")).containsExactly(PiiKind.POSTAL_ADDRESS)
        assertThat(kindsOf("1012 AB Amsterdam")).containsExactly(PiiKind.POSTAL_ADDRESS)
    }

    @Test
    fun a_postal_address_is_masked_where_it_is_written() {
        val finding = detect("Ship to 221B Baker Street").single()

        // The mask starts at the house number and ends with the street word: "Ship to" stays readable.
        val region = finding.regions.single()
        assertThat(region.left).isGreaterThan(0.05f + 2 * WORD_STEP - 0.01f)
        assertThat(finding.last4).isEmpty()
    }

    @Test
    fun a_town_after_digits_is_an_address_only_beside_a_street() {
        assertThat(kindsOf("10115 Berlin")).isEmpty()
        assertThat(kindsOf("2024 Annual Report")).isEmpty()
        assertThat(kindsOf("Hauptstraße 5", "10115 Berlin")).containsExactly(PiiKind.POSTAL_ADDRESS, PiiKind.POSTAL_ADDRESS)
    }

    @Test
    fun numbers_and_codes_that_only_look_like_postcodes_are_left_alone() {
        // Each of these has a shape a weaker pattern would take: an ID beside a state code, a model number, money, a table cell.
        assertThat(kindsOf("Customer ID 12345")).isEmpty()
        assertThat(kindsOf("ID 83702")).isEmpty()
        assertThat(kindsOf("Model A1 2000")).isEmpty()
        assertThat(kindsOf("Total 1250 EUR")).isEmpty()
        assertThat(kindsOf("Send 2 via post")).isEmpty()
        assertThat(kindsOf("Order 12345 Shipped")).isEmpty()
        assertThat(kindsOf("Room 4 Floor 2")).isEmpty()
        assertThat(kindsOf("IBAN GB82 WEST 1234 5698 7654 32")).containsExactly(PiiKind.IBAN)
    }

    @Test
    fun a_number_another_kind_claims_is_not_also_an_address() {
        // A phone number with a town after it is the phone number; the address kind is last in priority.
        assertThat(kindsOf("Tel +44 20 7946 0958")).containsExactly(PiiKind.PHONE)
    }

    // ---------------------------------------------------------------- behaviour

    @Test
    fun several_kinds_on_one_page_are_all_found_in_order() {
        val kinds = kindsOf(
            "Full name Anna Smith, DOB 02/11/1985, PAN ABCPE1234F",
            "Email info@example.org and card 4111 1111 1111 1111",
        )

        // Within a line the findings come out in kind priority, so the card is listed before the email on its line.
        assertThat(kinds).containsExactly(PiiKind.INDIAN_PAN, PiiKind.DATE_OF_BIRTH, PiiKind.CARD_NUMBER, PiiKind.EMAIL)
    }

    @Test
    fun a_number_is_reported_once_even_when_two_kinds_could_claim_it() {
        // Twelve digits with a plus-free phone format and an Aadhaar context: the Aadhaar claim wins, and the phone is not added.
        val kinds = kindsOf("Aadhaar 2345 6789 0124")

        assertThat(kinds).containsExactly(PiiKind.AADHAAR)
    }

    @Test
    fun a_word_without_a_box_is_reported_with_no_region_and_flagged_unmaskable() {
        val unplaced = OcrPageResult(
            pageId = "p",
            lines = listOf(
                OcrLine(
                    words = listOf(
                        OcrWord(text = "Email", corners = boxAt(0.05f, 0.05f), confidence = 0.9f),
                        OcrWord(text = "john@example.com", corners = emptyList(), confidence = 0.9f),
                    ),
                ),
            ),
            languageTag = "en",
            engine = "test",
            engineVersion = "1",
        )

        val email = PiiDetector.detect(pageIndex = 0, page = unplaced, today = today).single()

        assertThat(email.kind).isEqualTo(PiiKind.EMAIL)
        assertThat(email.regions).isEmpty()
        assertThat(email.unmaskable).isTrue()
    }

    @Test
    fun a_number_that_runs_into_a_street_address_stops_before_the_house_number() {
        val findings = detect("+44 20 7946 0958 12 Baker Street")

        assertThat(findings.single { it.kind == PiiKind.PHONE }.last4).isEqualTo("0958")
        assertThat(findings.map { it.kind }).contains(PiiKind.POSTAL_ADDRESS)
    }

    @Test
    fun an_extension_after_a_number_is_not_part_of_the_number() {
        assertThat(detect("Tel +44 20 7946 0958 ext 12").single { it.kind == PiiKind.PHONE }.last4).isEqualTo("0958")
        assertThat(detect("Tel +44 20 7946 0958 x12").single { it.kind == PiiKind.PHONE }.last4).isEqualTo("0958")
    }

    @Test
    fun a_long_international_number_is_masked_in_full() {
        assertThat(detect("Phone +49 30 1234 5678 90").single { it.kind == PiiKind.PHONE }.last4).isEqualTo("7890")
        assertThat(detect("Phone +358 40 123 4567 89").single { it.kind == PiiKind.PHONE }.last4).isEqualTo("6789")
    }

    @Test
    fun finding_ids_are_unique_within_a_page_and_carry_the_page_index() {
        val findings = PiiDetector.detect(
            pageIndex = 4,
            page = pageOf(listOf("Email a@example.com", "Email b@example.com", "SSN 123-45-6789")),
            today = today,
        )

        assertThat(findings.map { it.id }.toSet()).hasSize(3)
        assertThat(findings.all { it.pageIndex == 4 }).isTrue()
    }

    @Test
    fun a_finding_does_not_keep_the_value_it_found() {
        val finding = detect("SSN 123-45-6789").single()

        assertThat(finding.last4).isEqualTo("6789")
        assertThat(finding.toString()).doesNotContain("123-45")
    }

    // ---------------------------------------------------------------- precision corpus

    /**
     * The labelled corpus for the share-safe check (FR-AI-018: precision at least 95 %). Each case is one page as the
     * recogniser might read it, and the kinds a person reading it would say are on it. Negatives carry no kinds: the
     * order numbers, reference numbers, and dates that are not birth dates are the lines a validator has to refuse.
     */
    @Test
    fun the_labelled_corpus_reaches_at_least_95_percent_precision_and_recall() {
        var truePositives = 0
        var falsePositives = 0
        var missed = 0
        val mismatches = ArrayList<String>()

        CORPUS.forEach { case ->
            val found = PiiDetector.detect(pageIndex = 0, page = pageOf(case.lines), today = today).map { it.kind }
            val remaining = case.kinds.toMutableList()
            var caseFalse = 0
            found.forEach { kind ->
                if (remaining.remove(kind)) {
                    truePositives++
                } else {
                    falsePositives++
                    caseFalse++
                }
            }
            missed += remaining.size
            if (caseFalse > 0 || remaining.isNotEmpty()) {
                mismatches += "${case.lines} expected ${case.kinds} found $found"
            }
        }

        val precision = truePositives.toDouble() / (truePositives + falsePositives)
        val recall = truePositives.toDouble() / (truePositives + missed)
        assertWithMessage("Cases that did not match:\n" + mismatches.joinToString("\n"))
            .that(precision).isAtLeast(0.95)
        assertWithMessage("Cases that did not match:\n" + mismatches.joinToString("\n"))
            .that(recall).isAtLeast(0.95)
        assertThat(CORPUS.size).isAtLeast(40)
    }

    private data class Case(val lines: List<String>, val kinds: List<PiiKind>)

    private companion object {
        const val WORD_STEP = 0.065f

        fun c(lines: List<String>, vararg kinds: PiiKind) = Case(lines, kinds.toList())

        val CORPUS = listOf(
            // Email
            c(listOf("Email john.doe@example.com for the invoice"), PiiKind.EMAIL),
            c(listOf("Contact anna@mail.co.uk today"), PiiKind.EMAIL),
            c(listOf("Email info@example.org and card 4111 1111 1111 1111"), PiiKind.EMAIL, PiiKind.CARD_NUMBER),
            c(listOf("Email alex.smith@company.co.uk"), PiiKind.EMAIL),
            c(listOf("Email me at admin@corp.io, phone +1 (555) 123-4567"), PiiKind.EMAIL, PiiKind.PHONE),
            c(listOf("user@localhost")),
            // Phone
            c(listOf("Tel: +44 20 7946 0958"), PiiKind.PHONE),
            c(listOf("Mobile 9876543210"), PiiKind.PHONE),
            c(listOf("Call 555-123-4567 after noon"), PiiKind.PHONE),
            c(listOf("Mobile 98765 43210 and ref 4111"), PiiKind.PHONE),
            c(listOf("Tel. +91 98765 43210"), PiiKind.PHONE),
            c(listOf("Date of birth 14/08/1990 Phone 555 123 4567"), PiiKind.DATE_OF_BIRTH, PiiKind.PHONE),
            c(listOf("Tel 0800 123")),
            c(listOf("Order 9876543210")),
            // Date of birth
            c(listOf("DOB: 14/08/1990"), PiiKind.DATE_OF_BIRTH),
            c(listOf("Date of birth 1990-08-14"), PiiKind.DATE_OF_BIRTH),
            c(listOf("Birth date: 5 Jan 1992"), PiiKind.DATE_OF_BIRTH),
            c(listOf("Full name Anna Smith, DOB 02/11/1985, PAN ABCPE1234F"), PiiKind.DATE_OF_BIRTH, PiiKind.INDIAN_PAN),
            c(listOf("Due date 14/08/2024")),
            c(listOf("Birth certificate issued 12/05/2020")),
            c(listOf("Date of birth: 31/02/1990")),
            c(listOf("DOB 14/08/2099")),
            c(listOf("Dates 14.08.2024 and invoice 2024-0012")),
            // Cards
            c(listOf("Visa 4111111111111111 exp 12/27"), PiiKind.CARD_NUMBER),
            c(listOf("Card 4111 1111 1111 1111"), PiiKind.CARD_NUMBER),
            c(listOf("Mastercard 5555 5555 5555 4444"), PiiKind.CARD_NUMBER),
            c(listOf("Amex 378282246310005"), PiiKind.CARD_NUMBER),
            c(listOf("Order 4111111111111112")),
            c(listOf("Visa 4111 1111 1111 1113")),
            c(listOf("Serial 9999 0000 1111 2222")),
            c(listOf("Reference 1234 5678 9012 3456 7890")),
            // IBAN
            c(listOf("IBAN GB82 WEST 1234 5698 7654 32"), PiiKind.IBAN),
            c(listOf("DE89 3704 0044 0532 0130 00"), PiiKind.IBAN),
            c(listOf("NL91 ABNA 0417 1643 00"), PiiKind.IBAN),
            c(listOf("IBAN GB00 WEST 1234 5698 7654 32")),
            c(listOf("IBAN GB83 WEST 1234 5698 7654 32")),
            // Aadhaar, PAN and SSN
            c(listOf("Aadhaar 2345 6789 0124"), PiiKind.AADHAAR),
            c(listOf("Aadhaar card", "2345 6789 0124"), PiiKind.AADHAAR),
            c(listOf("Aadhaar: 2345 6789 0124 DOB 14/08/1990"), PiiKind.AADHAAR, PiiKind.DATE_OF_BIRTH),
            c(listOf("Aadhaar 2345 6789 0125")),
            c(listOf("Invoice 2024 0012 3456")),
            c(listOf("ID ABCPE1234F"), PiiKind.INDIAN_PAN),
            c(listOf("PAN ABCXE1234F")),
            c(listOf("SSN 123-45-6789"), PiiKind.US_SSN),
            c(listOf("SSN 000-45-6789")),
            c(listOf("Ref 123456789012")),
            // Passport zone and other text
            c(
                listOf(
                    "PASSPORT PASSEPORT",
                    "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
                    "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
                ),
                PiiKind.PASSPORT_ZONE,
            ),
            c(listOf("Passport number L898902C3 expires 2030")),
            c(listOf("Invoice INV-2024-0012 total 1,250.00 EUR")),
            c(listOf("Total 1,250.00 EUR on 14/08/2024")),
            c(listOf("Card 4111 1111 1111 1111", "IBAN GB82 WEST 1234 5698 7654 32"), PiiKind.CARD_NUMBER, PiiKind.IBAN),
            c(listOf("Page 3 of 12")),
            // Postal addresses (A3-015)
            c(listOf("Ship to 221B Baker Street"), PiiKind.POSTAL_ADDRESS),
            c(listOf("Anna Smith", "14 Elm Road", "London NW1 6XE"), PiiKind.POSTAL_ADDRESS, PiiKind.POSTAL_ADDRESS),
            c(listOf("Hauptstraße 5", "10115 Berlin"), PiiKind.POSTAL_ADDRESS, PiiKind.POSTAL_ADDRESS),
            c(listOf("Springfield, IL 62701"), PiiKind.POSTAL_ADDRESS),
            c(listOf("10115 Berlin")),
            c(listOf("Customer ID 12345")),
            c(listOf("Send 2 via post")),
        )

        fun boxAt(left: Float, top: Float): List<Point> = listOf(
            Point(left, top),
            Point(left + 0.06f, top),
            Point(left + 0.06f, top + 0.03f),
            Point(left, top + 0.03f),
        )

        fun pageOf(lines: List<String>): OcrPageResult = OcrPageResult(
            pageId = "page",
            lines = lines.mapIndexed { lineIndex, text -> lineOf(text, lineIndex) },
            languageTag = "en",
            engine = "test",
            engineVersion = "1",
        )

        fun lineOf(text: String, lineIndex: Int): OcrLine {
            val top = 0.05f + lineIndex * 0.05f
            val words = text.split(' ').filter { it.isNotEmpty() }.mapIndexed { index, word ->
                OcrWord(
                    text = word,
                    corners = boxAt(0.05f + index * WORD_STEP, top),
                    confidence = 0.9f,
                    lineIndex = lineIndex,
                )
            }
            return OcrLine(words = words)
        }
    }

    @Test
    fun a_date_beside_a_phone_label_is_not_a_phone_number() {
        assertThat(kindsOf("Phone appointment 15.03.2026 at noon")).isEmpty()
    }

    @Test
    fun a_phone_number_beside_a_phone_label_is_still_found() {
        assertThat(kindsOf("Tel 030 1234567")).containsExactly(PiiKind.PHONE)
    }
}
