// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What a barcode's text means, and, as importantly, what it must never be taken to mean (M1 1.7-08). */
class BarcodeContentParserTest {
    private fun parse(text: String, symbology: Symbology = Symbology.QR_CODE) =
        BarcodeContentParser.parse(text, symbology)

    // ---- web addresses

    @Test
    fun a_web_address_is_a_url_and_names_its_host_for_the_confirmation() {
        val content = parse("https://example.org/path?q=1#top") as BarcodeContent.Url

        assertThat(content.url).isEqualTo("https://example.org/path?q=1#top")
        assertThat(content.host).isEqualTo("example.org")
    }

    @Test
    fun the_host_is_the_part_after_any_user_information() {
        val content = parse("https://paypal.com@evil.example/login") as BarcodeContent.Url

        assertThat(content.host).isEqualTo("evil.example")
    }

    @Test
    fun a_backslash_ends_the_host_as_it_does_in_a_browser_so_the_user_part_cannot_hide_the_real_one() {
        // A browser reads `\` as `/`, so this address goes to evil.example, whatever comes after the backslash.
        val content = parse("https://evil.example\\@paypal.com/login") as BarcodeContent.Url

        assertThat(content.host).isEqualTo("evil.example")
    }

    @Test
    fun the_host_of_a_look_alike_address_is_the_whole_of_it_so_the_person_can_see_the_trick() {
        val content = parse("https://example.org.evil.test/login") as BarcodeContent.Url

        assertThat(content.host).isEqualTo("example.org.evil.test")
    }

    @Test
    fun only_http_and_https_are_ever_urls() {
        listOf(
            "javascript:alert(1)",
            "intent://scan/#Intent;scheme=zxing;end",
            "file:///sdcard/secret.txt",
            "data:text/html;base64,PHNjcmlwdD4=",
            "market://details?id=com.evil",
            "ftp://example.org/file",
        ).forEach { assertThat(parse(it)).isInstanceOf(BarcodeContent.Text::class.java) }
    }

    @Test
    fun an_address_with_whitespace_or_no_host_is_text() {
        assertThat(parse("https://exa mple.org")).isInstanceOf(BarcodeContent.Text::class.java)
        assertThat(parse("https://")).isInstanceOf(BarcodeContent.Text::class.java)
        assertThat(parse("http://\u0007bell.example")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    // ---- Wi-Fi

    @Test
    fun a_wifi_code_gives_the_network_and_its_password() {
        val wifi = parse("WIFI:T:WPA;S:Cafe Network;P:correct horse;;") as BarcodeContent.WiFi

        assertThat(wifi.ssid).isEqualTo("Cafe Network")
        assertThat(wifi.password).isEqualTo("correct horse")
        assertThat(wifi.security).isEqualTo(WifiSecurity.WPA)
        assertThat(wifi.hidden).isFalse()
    }

    @Test
    fun escaped_separators_in_a_wifi_name_and_password_are_the_characters_themselves() {
        val wifi = parse("WIFI:T:WPA;S:a\\;b\\:c;P:p\\\\w\\,d;H:true;;") as BarcodeContent.WiFi

        assertThat(wifi.ssid).isEqualTo("a;b:c")
        assertThat(wifi.password).isEqualTo("p\\w,d")
        assertThat(wifi.hidden).isTrue()
    }

    @Test
    fun an_open_network_has_no_password_even_if_the_code_carries_one() {
        val wifi = parse("WIFI:T:nopass;S:Guest;P:ignored;;") as BarcodeContent.WiFi

        assertThat(wifi.security).isEqualTo(WifiSecurity.OPEN)
        assertThat(wifi.password).isNull()
    }

    @Test
    fun a_wifi_code_with_no_network_name_is_text() {
        assertThat(parse("WIFI:T:WPA;P:secret;;")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    // ---- contacts

    @Test
    fun a_vcard_gives_the_contact() {
        val card = """
            BEGIN:VCARD
            VERSION:3.0
            N:Lovelace;Ada;;;
            FN:Ada Lovelace
            ORG:Analytical Engines Ltd
            TITLE:Programmer
            TEL;TYPE=CELL:+44 20 7946 0958
            EMAIL;TYPE=INTERNET:ada@example.org
            URL:https://example.org/ada
            ADR;TYPE=WORK:;;1 Engine Way;London;;EC1;UK
            NOTE:First programmer
            END:VCARD
        """.trimIndent()

        val contact = parse(card) as BarcodeContent.Contact

        assertThat(contact.name).isEqualTo("Ada Lovelace")
        assertThat(contact.organisation).isEqualTo("Analytical Engines Ltd")
        assertThat(contact.title).isEqualTo("Programmer")
        assertThat(contact.phones).containsExactly("+44 20 7946 0958")
        assertThat(contact.emails).containsExactly("ada@example.org")
        assertThat(contact.urls).containsExactly("https://example.org/ada")
        assertThat(contact.address).contains("1 Engine Way")
        assertThat(contact.note).isEqualTo("First programmer")
    }

    @Test
    fun a_vcard_with_only_a_structured_name_reads_given_then_family() {
        val contact = parse("BEGIN:VCARD\nN:Turing;Alan;;;\nEND:VCARD") as BarcodeContent.Contact

        assertThat(contact.name).isEqualTo("Alan Turing")
    }

    @Test
    fun an_escaped_semicolon_inside_a_name_field_stays_inside_that_field() {
        // Family name "Smith;Jr", given name "John": the escaped `;` must not move "John" into the family's place.
        val contact = parse("BEGIN:VCARD\nN:Smith\\;Jr;John;;;\nEND:VCARD") as BarcodeContent.Contact

        assertThat(contact.name).isEqualTo("John Smith;Jr")
    }

    @Test
    fun a_folded_vcard_line_is_joined() {
        val contact = parse("BEGIN:VCARD\r\nFN:Ada\r\n  Lovelace\r\nEND:VCARD") as BarcodeContent.Contact

        assertThat(contact.name).isEqualTo("Ada Lovelace")
    }

    @Test
    fun an_escaped_backslash_before_an_n_is_a_backslash_and_not_a_line_break() {
        // The note is `C:\new`, written with its backslash escaped: `C:\\new` in the code. The `n` after it is a letter.
        val contact = parse("BEGIN:VCARD\nFN:Ada\nNOTE:C:\\\\new\nEND:VCARD") as BarcodeContent.Contact

        assertThat(contact.note).isEqualTo("C:\\new")
    }

    @Test
    fun a_vcard_with_nothing_to_keep_is_text() {
        assertThat(parse("BEGIN:VCARD\nVERSION:3.0\nEND:VCARD")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    @Test
    fun a_mecard_gives_the_contact_and_reverses_the_name() {
        val contact = parse("MECARD:N:Lovelace,Ada;TEL:+442079460958;EMAIL:ada@example.org;;") as BarcodeContent.Contact

        assertThat(contact.name).isEqualTo("Ada Lovelace")
        assertThat(contact.phones).containsExactly("+442079460958")
        assertThat(contact.emails).containsExactly("ada@example.org")
    }

    // ---- mail, phone, text message, place, calendar

    @Test
    fun mailto_gives_the_address_subject_and_body() {
        val email = parse("mailto:ada@example.org?subject=Hello%20there&body=Line+one") as BarcodeContent.Email

        assertThat(email.address).isEqualTo("ada@example.org")
        assertThat(email.subject).isEqualTo("Hello there")
        assertThat(email.body).isEqualTo("Line one")
    }

    @Test
    fun matmsg_is_an_email() {
        val email = parse("MATMSG:TO:ada@example.org;SUB:Hi;BODY:Text;;") as BarcodeContent.Email

        assertThat(email.address).isEqualTo("ada@example.org")
        assertThat(email.subject).isEqualTo("Hi")
    }

    @Test
    fun a_malformed_address_is_text_not_an_email() {
        assertThat(parse("mailto:not an address")).isInstanceOf(BarcodeContent.Text::class.java)
        assertThat(parse("mailto:a@@b.c")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    @Test
    fun tel_gives_the_number_and_a_non_number_is_text() {
        assertThat((parse("tel:+49 30 1234567") as BarcodeContent.Phone).number).isEqualTo("+49 30 1234567")
        assertThat(parse("tel:call-me-maybe")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    @Test
    fun sms_in_both_its_spellings_gives_number_and_body() {
        val a = parse("sms:+4915112345678?body=Hi%20there") as BarcodeContent.Sms
        val b = parse("SMSTO:+4915112345678:Hi there") as BarcodeContent.Sms

        assertThat(a.number).isEqualTo("+4915112345678")
        assertThat(a.body).isEqualTo("Hi there")
        assertThat(b.number).isEqualTo("+4915112345678")
        assertThat(b.body).isEqualTo("Hi there")
    }

    @Test
    fun geo_gives_the_place_and_refuses_impossible_coordinates() {
        val place = parse("geo:52.5200,13.4050?q=Berlin") as BarcodeContent.Geo

        assertThat(place.latitude).isWithin(1e-9).of(52.52)
        assertThat(place.longitude).isWithin(1e-9).of(13.405)
        assertThat(place.label).isEqualTo("Berlin")
        assertThat(parse("geo:123.0,13.0")).isInstanceOf(BarcodeContent.Text::class.java)
        assertThat(parse("geo:north,east")).isInstanceOf(BarcodeContent.Text::class.java)
    }

    @Test
    fun a_calendar_event_gives_its_summary_and_times() {
        val event = parse(
            "BEGIN:VEVENT\nSUMMARY:Review\nDTSTART:20261008T140000Z\nDTEND:20261008T150000Z\n" +
                "LOCATION:Room 4\nEND:VEVENT",
        ) as BarcodeContent.CalendarEvent

        assertThat(event.summary).isEqualTo("Review")
        assertThat(event.start).isEqualTo("20261008T140000Z")
        assertThat(event.end).isEqualTo("20261008T150000Z")
        assertThat(event.location).isEqualTo("Room 4")
        assertThat(event.startZone).isNull()
    }

    @Test
    fun a_calendar_time_written_in_a_named_zone_keeps_the_zone() {
        val event = parse(
            "BEGIN:VEVENT\nSUMMARY:Call\nDTSTART;TZID=America/New_York:20261008T090000\n" +
                "DTEND;VALUE=DATE-TIME;TZID=\"Europe/Berlin\":20261008T160000\nEND:VEVENT",
        ) as BarcodeContent.CalendarEvent

        assertThat(event.start).isEqualTo("20261008T090000")
        assertThat(event.startZone).isEqualTo("America/New_York")
        assertThat(event.end).isEqualTo("20261008T160000")
        assertThat(event.endZone).isEqualTo("Europe/Berlin")
    }

    // ---- payments and products

    @Test
    fun a_payment_request_is_shown_with_its_destination_and_is_not_a_url() {
        val bitcoin = parse("bitcoin:bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq?amount=0.01") as BarcodeContent.Payment
        val upi = parse("upi://pay?pa=shop@bank&pn=Shop&am=10") as BarcodeContent.Payment

        assertThat(bitcoin.scheme).isEqualTo("bitcoin")
        assertThat(bitcoin.destination).isEqualTo("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq")
        assertThat(upi.scheme).isEqualTo("upi")
        // The payee is the `pa` field; the path of a UPI request is only the word "pay".
        assertThat(upi.destination).isEqualTo("shop@bank")
        // What each asks for is shown with it (A1c-019).
        assertThat(bitcoin.amount).isEqualTo("0.01 BTC")
        assertThat(upi.amount).isEqualTo("INR 10")
    }

    @Test
    fun an_amount_that_is_not_a_positive_figure_is_not_shown_as_one() {
        val negative = parse("upi://pay?pa=shop@bank&am=-5") as BarcodeContent.Payment
        val words = parse("bitcoin:bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq?amount=lots") as BarcodeContent.Payment
        val none = parse("bitcoin:bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq") as BarcodeContent.Payment
        val euros = parse("upi://pay?pa=shop@bank&am=2.50&cu=eur") as BarcodeContent.Payment

        assertThat(negative.amount).isNull()
        assertThat(words.amount).isNull()
        assertThat(none.amount).isNull()
        assertThat(euros.amount).isEqualTo("EUR 2.50")
    }

    @Test
    fun a_european_transfer_code_is_a_payment_with_the_payee_and_iban() {
        val epc = "BCD\n002\n1\nSCT\nBICABCDE\nAda Lovelace\nDE89370400440532013000\nEUR12.34\n"

        val payment = parse(epc) as BarcodeContent.Payment

        assertThat(payment.scheme).isEqualTo("sepa")
        assertThat(payment.destination).isEqualTo("Ada Lovelace - DE89370400440532013000")
        assertThat(payment.amount).isEqualTo("EUR 12.34")
        // A transfer that leaves the sum to the payer has an empty eighth line.
        val open = parse("BCD\n002\n1\nSCT\nBICABCDE\nAda Lovelace\nDE89370400440532013000\n\n") as BarcodeContent.Payment
        assertThat(open.amount).isNull()
    }

    @Test
    fun a_retail_number_is_a_product_and_the_same_digits_in_a_qr_code_are_text() {
        assertThat(parse("5901234123457", Symbology.EAN_13)).isEqualTo(
            BarcodeContent.Product("5901234123457", "5901234123457", Symbology.EAN_13),
        )
        assertThat(parse("5901234123457", Symbology.QR_CODE)).isInstanceOf(BarcodeContent.Text::class.java)
    }

    // ---- everything else

    @Test
    fun plain_text_is_text_and_keeps_its_exact_characters() {
        val content = parse("  Hello, 世界  ")

        assertThat(content).isEqualTo(BarcodeContent.Text("  Hello, 世界  "))
    }

    @Test
    fun an_empty_or_enormous_payload_is_text_and_never_throws() {
        assertThat(parse("")).isInstanceOf(BarcodeContent.Text::class.java)
        assertThat(parse("x".repeat(100_000))).isInstanceOf(BarcodeContent.Text::class.java)
    }

    @Test
    fun hostile_input_never_throws() {
        listOf(
            "WIFI:", "WIFI:;;;;", "WIFI:S:\\", "BEGIN:VCARD", "BEGIN:VEVENT", "mailto:", "mailto:?", "tel:",
            "sms:", "geo:", "geo:,", "MECARD:", "MATMSG:", "%", "%4", "%zz", "https://%", "\\", ";;;;;;;", "\u0000",
            "BCD\n", "bitcoin:",
        ).forEach { parse(it) }
    }

    @Test
    fun percent_decoding_keeps_characters_outside_the_basic_plane_whole() {
        assertThat(BarcodeContentParser.percentDecode("%F0%9F%98%80")).isEqualTo("\uD83D\uDE00")
        assertThat(BarcodeContentParser.percentDecode("\uD83D\uDE00 ok")).isEqualTo("\uD83D\uDE00 ok")
    }

    @Test
    fun percent_decoding_handles_utf8_and_leaves_a_broken_escape_alone() {
        assertThat(BarcodeContentParser.percentDecode("caf%C3%A9")).isEqualTo("café")
        assertThat(BarcodeContentParser.percentDecode("100%")).isEqualTo("100%")
        assertThat(BarcodeContentParser.percentDecode("50%zz")).isEqualTo("50%zz")
        assertThat(BarcodeContentParser.percentDecode("%+4")).isEqualTo("%+4")
        assertThat(BarcodeContentParser.percentDecode("%-1")).isEqualTo("%-1")
        assertThat(BarcodeContentParser.percentDecode("a+b")).isEqualTo("a+b")
        assertThat(BarcodeContentParser.percentDecode("a+b", plusIsSpace = true)).isEqualTo("a b")
    }

    @Test
    fun the_reader_names_map_to_symbologies() {
        assertThat(Symbology.fromReaderName("QRCode")).isEqualTo(Symbology.QR_CODE)
        assertThat(Symbology.fromReaderName("QR Code")).isEqualTo(Symbology.QR_CODE)
        assertThat(Symbology.fromReaderName("Data Matrix")).isEqualTo(Symbology.DATA_MATRIX)
        assertThat(Symbology.fromReaderName("EAN-13")).isEqualTo(Symbology.EAN_13)
        assertThat(Symbology.fromReaderName("Code 128")).isEqualTo(Symbology.CODE_128)
        assertThat(Symbology.fromReaderName("Code 39 Standard")).isEqualTo(Symbology.CODE_39)
        assertThat(Symbology.fromReaderName("DataBar Expanded")).isEqualTo(Symbology.DATABAR)
        assertThat(Symbology.fromReaderName("Micro QR Code")).isEqualTo(Symbology.MICRO_QR)
        assertThat(Symbology.fromReaderName("MicroQRCode")).isEqualTo(Symbology.MICRO_QR)
        assertThat(Symbology.fromReaderName("Code39Std")).isEqualTo(Symbology.CODE_39)
        assertThat(Symbology.fromReaderName("CompactPDF417")).isEqualTo(Symbology.PDF417)
        assertThat(Symbology.fromReaderName("DataBarExp")).isEqualTo(Symbology.DATABAR)
        assertThat(Symbology.fromReaderName("UPCA")).isEqualTo(Symbology.UPC_A)
        assertThat(Symbology.fromReaderName("something new")).isEqualTo(Symbology.OTHER)
    }
}
