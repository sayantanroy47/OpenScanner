// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.net.toUri
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.ContactPhone
import app.openscanner.core.domain.extract.PhoneLabel
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.EntityAction
import app.openscanner.feature.document.impl.ContactIntent
import app.openscanner.feature.document.impl.IcsWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The Android intents the proactive section starts (M6 6.3, FR-OCR-018, FR-AI-011).
 *
 * Each one is handed to another app and started only from a tap on its control. None of them grants a permission or changes
 * anything here: the dialer dials only when the person presses call, the mail app sends only when the person sends, the calendar
 * adds the event only when the person saves it, and the Contacts app saves only when the person saves. That is why the calendar
 * and contact intents need no calendar or contacts permission: OpenScanner proposes, and the other app does the saving.
 */
internal object ProactiveIntents {
    /** The intent for a text action from the document's text, or null for a copy (the screen copies that itself). */
    fun forEntityAction(action: EntityAction, calendarTitle: String): Intent? = when (action) {
        // A number read from the page can hold a `#` or `*` (a service code). Left raw, `#` would start a fragment and the dialler
        // would dial a shorter number, so `#` is percent-encoded. `+` and `*` stay readable: the dialler decodes both forms alike.
        is EntityAction.Call -> {
            Intent(Intent.ACTION_DIAL, ("tel:" + Uri.encode(action.number, "+*")).toUri())
        }

        is EntityAction.SaveContact -> {
            val phone = ContactPhone(action.number, PhoneLabel.OTHER)
            ContactIntent.insert(ContactDraft(phones = listOf(phone)))
        }

        is EntityAction.Email -> {
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", action.address, null))
        }

        is EntityAction.Open -> {
            Intent(Intent.ACTION_VIEW, action.url.toUri())
        }

        is EntityAction.ShowOnMap -> {
            Intent(Intent.ACTION_VIEW, "geo:0,0?q=${Uri.encode(action.address)}".toUri())
        }

        is EntityAction.AddToCalendar -> {
            allDayEvent(calendarTitle, action.date)
        }

        is EntityAction.Copy -> {
            null
        }
    }

    /** An all-day calendar event on [date], for the calendar app to save if the person does (FR-AI-011). */
    fun allDayEvent(title: String, date: LocalDate): Intent {
        // All-day events are stored from midnight UTC of their date, which is how calendar apps read a date with no time.
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + DAY_MILLIS)
    }

    /**
     * The calendar file (.ics text) of one due date: an all-day event on its day, with a reminder the day before (FR-AI-011,
     * FR-SND-017). The UID is the document's and the date's, so the same date shared again is the same event. The text is only
     * handed to a calendar app by the share sheet; nothing is scheduled here.
     */
    fun calendarFileText(due: DueRecord, title: String, description: String, stamp: Instant): String = IcsWriter.allDayEvent(
        uid = IcsWriter.uid(due.documentId.value, due.date),
        date = due.date,
        summary = title,
        description = description,
        stamp = stamp,
        alarmTrigger = REMINDER_THE_DAY_BEFORE,
    )

    /**
     * A plain-text task for whichever task or notes app the person picks from the share sheet. Nothing is created here: the other app
     * creates the task when the person chooses it and saves it.
     */
    fun taskShare(subject: String, text: String, chooserTitle: String): Intent {
        val share = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, text)
        return Intent.createChooser(share, chooserTitle)
    }

    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

    /** The alarm of a calendar file: one day before the event, as an RFC 5545 duration. */
    private const val REMINDER_THE_DAY_BEFORE = "-P1D"
}
