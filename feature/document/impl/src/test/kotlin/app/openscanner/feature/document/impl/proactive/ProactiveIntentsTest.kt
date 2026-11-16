// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import android.content.Intent
import android.provider.CalendarContract
import android.provider.ContactsContract
import app.openscanner.core.domain.proactive.EntityAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * What each text action and each reminder control hands to another app (M6 6.3, FR-OCR-018). The intents are only described here;
 * each one is started by a tap, and the app it goes to does the dialling, sending, saving or sharing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ProactiveIntentsTest {
    @Test
    fun a_phone_number_is_dialled_not_called() {
        val intent = ProactiveIntents.forEntityAction(EntityAction.Call("+442079460958"), calendarTitle = "x")!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_DIAL)
        assertThat(intent.data.toString()).isEqualTo("tel:+442079460958")
    }

    @Test
    fun a_service_code_keeps_its_hash_when_it_is_dialled() {
        // A `#` in the number is part of the dialled code, not the start of a fragment that would be dropped.
        val intent = ProactiveIntents.forEntityAction(EntityAction.Call("*21#"), calendarTitle = "x")!!

        assertThat(intent.data?.schemeSpecificPart).isEqualTo("*21#")
        assertThat(intent.data?.fragment).isNull()
    }

    @Test
    fun a_phone_number_can_be_saved_as_a_contact_through_the_contacts_app() {
        val intent = ProactiveIntents.forEntityAction(EntityAction.SaveContact("+442079460958"), calendarTitle = "x")!!

        assertThat(intent.action).isEqualTo(ContactsContract.Intents.Insert.ACTION)
        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.PHONE)).isEqualTo("+442079460958")
    }

    @Test
    fun an_e_mail_address_opens_the_mail_app_addressed_and_does_not_send() {
        val intent = ProactiveIntents.forEntityAction(EntityAction.Email("ops@acme.com"), calendarTitle = "x")!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_SENDTO)
        assertThat(intent.data?.scheme).isEqualTo("mailto")
        assertThat(intent.data?.schemeSpecificPart).isEqualTo("ops@acme.com")
    }

    @Test
    fun a_link_is_opened_in_the_browser() {
        val intent = ProactiveIntents.forEntityAction(EntityAction.Open("https://acme.com/pay"), calendarTitle = "x")!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.data.toString()).isEqualTo("https://acme.com/pay")
    }

    @Test
    fun an_address_is_shown_on_a_map_as_a_search_for_the_text() {
        val intent = ProactiveIntents.forEntityAction(EntityAction.ShowOnMap("14 MG Road"), calendarTitle = "x")!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.data?.scheme).isEqualTo("geo")
        // A geo: URI is opaque (no hierarchy, so no query parameters to read); its scheme-specific part is the position and the query.
        assertThat(intent.data?.schemeSpecificPart).isEqualTo("0,0?q=14 MG Road")
    }

    @Test
    fun a_date_is_an_all_day_calendar_event_that_the_calendar_app_saves_if_the_person_does() {
        val date = LocalDate.of(2026, 11, 1)
        val intent = ProactiveIntents.forEntityAction(EntityAction.AddToCalendar(date), calendarTitle = "Bill due")!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_INSERT)
        assertThat(intent.data).isEqualTo(CalendarContract.Events.CONTENT_URI)
        assertThat(intent.getStringExtra(CalendarContract.Events.TITLE)).isEqualTo("Bill due")
        assertThat(intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false)).isTrue()
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertThat(intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L)).isEqualTo(start)
        assertThat(intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L)).isEqualTo(start + DAY)
    }

    @Test
    fun a_copy_is_no_intent_because_the_screen_copies_it_itself() {
        assertThat(ProactiveIntents.forEntityAction(EntityAction.Copy("12,50 EUR"), calendarTitle = "x")).isNull()
    }

    @Test
    fun a_task_is_shared_as_plain_text_through_the_share_sheet_and_nothing_is_created_here() {
        val intent = ProactiveIntents.taskShare(subject = "Due: 1 Nov", text = "Due: 1 Nov", chooserTitle = "Share the task with")

        assertThat(intent.action).isEqualTo(Intent.ACTION_CHOOSER)
        val share = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertThat(share.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(share.type).isEqualTo("text/plain")
        assertThat(share.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Due: 1 Nov")
    }

    @Test
    fun the_calendar_day_is_read_from_utc_midnight_whatever_the_phones_zone() {
        val date = LocalDate.of(2026, 11, 1)
        val inKolkata = date.atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
        val intent = ProactiveIntents.allDayEvent("x", date)

        assertThat(intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L)).isNotEqualTo(inKolkata)
    }

    private companion object {
        const val DAY = 24L * 60L * 60L * 1000L
    }
}
