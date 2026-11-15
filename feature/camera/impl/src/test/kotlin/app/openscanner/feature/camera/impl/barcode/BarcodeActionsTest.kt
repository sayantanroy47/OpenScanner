// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.BarcodeContentParser
import app.openscanner.engine.barcode.Symbology
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** What a code may do, and what it may not (M1 1.7-08). */
class BarcodeActionsTest {
    private fun actions(text: String, symbology: Symbology = Symbology.QR_CODE) =
        actionsFor(BarcodeContentParser.parse(text, symbology))

    @Test
    fun a_web_address_is_opened_only_after_confirmation_and_shows_its_host() {
        val open = actions("https://example.org/x").filterIsInstance<BarcodeAction.OpenUrl>().single()

        assertThat(open.needsConfirmation).isTrue()
        assertThat(open.host).isEqualTo("example.org")
    }

    @Test
    fun the_confirmation_names_the_host_the_browser_goes_to_not_the_user_part() {
        val open = actions("https://paypal.com@evil.example:8443/login").filterIsInstance<BarcodeAction.OpenUrl>().single()

        assertThat(open.host).isEqualTo("evil.example")
    }

    @Test
    fun a_backslash_before_the_at_sign_does_not_show_the_wrong_host_either() {
        // java.net.URI will not read a backslash, so this is the parser's host; a browser goes to evil.example.
        val open = actions("https://evil.example\\@paypal.com/login").filterIsInstance<BarcodeAction.OpenUrl>().single()

        assertThat(open.host).isEqualTo("evil.example")
    }

    @Test
    fun a_payment_request_can_only_be_copied() {
        val offered = actions("bitcoin:bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq?amount=1")

        assertThat(offered).hasSize(1)
        assertThat(offered.single()).isInstanceOf(BarcodeAction.Copy::class.java)
        val copied = (offered.single() as BarcodeAction.Copy).text
        assertThat(copied).isEqualTo("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq")
    }

    @Test
    fun nothing_but_a_web_address_ever_needs_confirmation_or_leaves_the_app_unasked() {
        val everyKind = listOf(
            "https://example.org", "WIFI:T:WPA;S:n;P:p;;", "BEGIN:VCARD\nFN:Ada\nEND:VCARD", "mailto:a@b.co",
            "tel:+4930123",
            "sms:+4930123?body=x", "geo:1.0,2.0", "BEGIN:VEVENT\nSUMMARY:x\nDTSTART:20261008\nEND:VEVENT", "plain text",
        )
        everyKind.flatMap { actions(it) }.filter { it.needsConfirmation }.forEach {
            assertThat(it).isInstanceOf(BarcodeAction.OpenUrl::class.java)
        }
    }

    @Test
    fun a_wifi_network_can_be_joined_and_its_password_copied() {
        val offered = actions("WIFI:T:WPA;S:Cafe;P:secret;;")

        assertThat(offered.first()).isInstanceOf(BarcodeAction.JoinWifi::class.java)
        assertThat(offered.filterIsInstance<BarcodeAction.CopyPassword>().single().password).isEqualTo("secret")
    }

    @Test
    fun an_open_network_has_no_password_to_copy() {
        assertThat(actions("WIFI:T:nopass;S:Guest;;").filterIsInstance<BarcodeAction.CopyPassword>()).isEmpty()
    }

    @Test
    fun each_kind_gets_its_own_first_action() {
        assertThat(actions("BEGIN:VCARD\nFN:Ada\nEND:VCARD").first()).isInstanceOf(BarcodeAction.AddContact::class.java)
        assertThat(actions("mailto:a@b.co").first()).isInstanceOf(BarcodeAction.ComposeEmail::class.java)
        assertThat(actions("tel:+4930123").first()).isInstanceOf(BarcodeAction.Dial::class.java)
        assertThat(actions("sms:+4930123?body=x").first()).isInstanceOf(BarcodeAction.SendSms::class.java)
        assertThat(actions("geo:1.0,2.0").first()).isInstanceOf(BarcodeAction.ShowOnMap::class.java)
        val event = actions("BEGIN:VEVENT\nSUMMARY:x\nEND:VEVENT").first()
        assertThat(event).isInstanceOf(BarcodeAction.AddEvent::class.java)
    }

    @Test
    fun plain_text_and_products_can_be_copied_and_shared() {
        assertThat(actions("hello").map { it::class })
            .containsExactly(BarcodeAction.Copy::class, BarcodeAction.Share::class)
        assertThat(actions("5901234123457", Symbology.EAN_13)).hasSize(2)
    }

    // ---- calendar times

    private val berlin = ZoneId.of("Europe/Berlin")

    @Test
    fun a_utc_time_is_that_instant() {
        val expected = ZonedDateTime.of(2026, 10, 8, 14, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        assertThat(IcalTime.parse("20261008T140000Z", berlin)).isEqualTo(expected)
    }

    @Test
    fun a_floating_time_is_in_the_persons_own_zone() {
        val expected = ZonedDateTime.of(2026, 10, 8, 14, 0, 0, 0, berlin).toInstant().toEpochMilli()

        assertThat(IcalTime.parse("20261008T140000", berlin)).isEqualTo(expected)
    }

    @Test
    fun a_bare_date_is_utc_midnight_of_that_day_whatever_the_zone() {
        val expected = ZonedDateTime.of(2026, 10, 8, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        assertThat(IcalTime.parse("20261008", berlin)).isEqualTo(expected)
        assertThat(IcalTime.isAllDay("20261008")).isTrue()
        assertThat(IcalTime.isAllDay("20261008T140000Z")).isFalse()
    }

    @Test
    fun an_all_day_date_is_the_same_day_in_a_zone_east_and_a_zone_west_of_utc() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val losAngeles = ZoneId.of("America/Los_Angeles")

        // Local midnight in Tokyo is the previous day in UTC, so a local reading would start the event on 7 October.
        assertThat(IcalTime.parse("20261008", tokyo)).isEqualTo(IcalTime.parse("20261008", losAngeles))
        assertThat(IcalTime.display("20261008", tokyo)).isEqualTo(IcalTime.display("20261008", losAngeles))
        assertThat(IcalTime.display("20261008", tokyo)).isEqualTo(IcalTime.display("20261008", ZoneOffset.UTC))
        assertThat(IcalTime.display("20261008", losAngeles)).doesNotContain("20261008")
    }

    @Test
    fun an_all_day_event_runs_from_utc_midnight_to_the_midnight_after_its_last_day() {
        val start = ZonedDateTime.of(2026, 10, 8, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val dayAfter = ZonedDateTime.of(2026, 10, 9, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val dayAfterTheTwo = ZonedDateTime.of(2026, 10, 10, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        // An end date is exclusive, as DTEND is: "20261010" ends the event after the 9th.
        assertThat(IcalTime.allDayRange("20261008", "20261010")).isEqualTo(start to dayAfterTheTwo)
        // With no end, the event is one day.
        assertThat(IcalTime.allDayRange("20261008", null)).isEqualTo(start to dayAfter)
        // A timed start is not all-day.
        assertThat(IcalTime.allDayRange("20261008T140000Z", null)).isNull()
    }

    @Test
    fun a_calendar_time_is_shown_as_a_date_and_time_and_other_text_is_left_as_it_was() {
        val shown = IcalTime.display("20261008T140000Z", berlin)!!

        assertThat(shown).contains("2026")
        assertThat(shown).doesNotContain("T140000")
        assertThat(IcalTime.display("20261008", berlin)).doesNotContain("20261008")
        assertThat(IcalTime.display("tomorrow", berlin)).isEqualTo("tomorrow")
        assertThat(IcalTime.display(null, berlin)).isNull()
    }

    @Test
    fun a_property_parameter_prefix_is_ignored_and_junk_is_null() {
        assertThat(IcalTime.parse("TZID=Europe/Berlin:20261008T140000", berlin)).isNotNull()
        assertThat(IcalTime.parse("tomorrow", berlin)).isNull()
        assertThat(IcalTime.parse("20261340T250000Z", berlin)).isNull()
        assertThat(IcalTime.parse(null, berlin)).isNull()
    }

    @Test
    fun a_host_whose_letters_are_not_what_they_look_like_is_spelled_out() {
        // "pаypal.com" with a Cyrillic a (U+0430).
        assertThat(spelledHostOf("pаypal.com")).startsWith("xn--")
        assertThat(spelledHostOf("paypal.com")).isNull()
    }

    @Test
    fun a_time_with_a_named_zone_is_read_in_that_zone_and_an_unknown_name_falls_back() {
        val newYork = IcalTime.zoneOf("America/New_York")!!
        val expected = ZonedDateTime.of(2026, 10, 8, 9, 0, 0, 0, newYork).toInstant().toEpochMilli()

        assertThat(IcalTime.parse("20261008T090000", newYork)).isEqualTo(expected)
        // Read in Berlin's zone instead, the event would be six hours early.
        assertThat(IcalTime.parse("20261008T090000", berlin)).isNotEqualTo(expected)
        assertThat(IcalTime.zoneOf("Eastern Standard Time")).isNull()
        assertThat(IcalTime.zoneOf(null)).isNull()
    }

    @Test
    fun a_wifi_entry_kept_without_its_password_is_not_offered_for_copying_but_other_entries_are() {
        assertThat(isWholeCode(historyText("WIFI:T:WPA;S:Cafe;P:secret;;"))).isFalse()
        assertThat(isWholeCode(historyText("WIFI:T:nopass;S:Open;;"))).isTrue()
        assertThat(isWholeCode("https://example.org")).isTrue()
    }

    @Test
    fun the_history_keeps_a_wifi_code_without_its_password_and_every_other_code_as_read() {
        val kept = historyText("WIFI:T:WPA;S:Cafe\\;Net;P:secret123;H:true;;")
        val wifi = BarcodeContentParser.parse(kept) as app.openscanner.engine.barcode.BarcodeContent.WiFi

        assertThat(kept).doesNotContain("secret123")
        assertThat(wifi.ssid).isEqualTo("Cafe;Net")
        assertThat(wifi.hidden).isTrue()
        assertThat(wifi.passwordNotKept()).isTrue()
        assertThat(historyText("https://example.org")).isEqualTo("https://example.org")
        assertThat(historyText("WIFI:T:nopass;S:Open;;")).isEqualTo("WIFI:T:nopass;S:Open;;")
    }
}
