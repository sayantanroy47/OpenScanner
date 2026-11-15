// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.BarcodeContent
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * What the result sheet offers for a barcode (M1 1.7-08).
 *
 * The list is a pure function of the content, so a test can state exactly what a code of each kind may do - and, as
 * importantly, what it may not. The rules it encodes:
 *
 * - **A web address is opened only after the person has been shown where it goes** ([needsConfirmation]).
 * - **A payment request offers nothing but copy**: no action here moves money, and none will.
 * - Every kind can be copied and shared as text, because that is always what the person might want.
 */
internal sealed interface BarcodeAction {
    /** True when the action leaves the app and the sheet must show what it will do first. */
    val needsConfirmation: Boolean get() = false

    data class OpenUrl(val url: String, val host: String) : BarcodeAction {
        override val needsConfirmation: Boolean get() = true
    }

    /** Offers the network to the system, which asks the person; falls back to copying the password. */
    data class JoinWifi(val content: BarcodeContent.WiFi) : BarcodeAction

    data class CopyPassword(val password: String) : BarcodeAction

    data class AddContact(val contact: BarcodeContent.Contact) : BarcodeAction

    data class ComposeEmail(val email: BarcodeContent.Email) : BarcodeAction

    data class Dial(val number: String) : BarcodeAction

    data class SendSms(val number: String, val body: String?) : BarcodeAction

    data class ShowOnMap(val latitude: Double, val longitude: Double, val label: String?) : BarcodeAction

    data class AddEvent(val event: BarcodeContent.CalendarEvent) : BarcodeAction

    data class Copy(val text: String) : BarcodeAction

    data class Share(val text: String) : BarcodeAction
}

/**
 * The host a browser would really go to, for the confirmation: an address's `user:password@` part and its port are not the
 * host, and "https://paypal.com@evil.example/" goes to evil.example. The parser's own host is kept for an address that
 * java.net.URI will not read, with the same two parts taken off.
 */
internal fun browserHostOf(content: BarcodeContent.Url): String =
    runCatching { java.net.URI(content.url).host }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: content.host.substringAfterLast('@').substringBefore(':')

/**
 * The host as the network spells it (`xn--...`), when that is not how it looks (A1c-023): a host with a Cyrillic `a` looks the
 * same as the Latin one, and browsers show the spelled-out form for exactly that reason. Null for a plain host, or one that
 * cannot be spelled out.
 */
internal fun spelledHostOf(host: String): String? {
    if (host.all { it.code < ASCII_LIMIT }) return null
    return runCatching { java.net.IDN.toASCII(host, java.net.IDN.ALLOW_UNASSIGNED) }.getOrNull()
        ?.takeIf { it.isNotEmpty() && !it.equals(host, ignoreCase = true) }
}

private const val ASCII_LIMIT = 128

/** The actions for [content], most useful first. */
internal fun actionsFor(content: BarcodeContent): List<BarcodeAction> {
    val specific: List<BarcodeAction> = when (content) {
        is BarcodeContent.Url -> listOf(BarcodeAction.OpenUrl(content.url, browserHostOf(content)))

        is BarcodeContent.WiFi -> buildList {
            add(BarcodeAction.JoinWifi(content))
            content.password?.let { add(BarcodeAction.CopyPassword(it)) }
        }

        is BarcodeContent.Contact -> listOf(BarcodeAction.AddContact(content))

        is BarcodeContent.Email -> listOf(BarcodeAction.ComposeEmail(content))

        is BarcodeContent.Phone -> listOf(BarcodeAction.Dial(content.number))

        is BarcodeContent.Sms -> listOf(BarcodeAction.SendSms(content.number, content.body))

        is BarcodeContent.Geo -> listOf(BarcodeAction.ShowOnMap(content.latitude, content.longitude, content.label))

        is BarcodeContent.CalendarEvent -> listOf(BarcodeAction.AddEvent(content))

        // Shown and copyable, never acted on: nothing here moves money.
        is BarcodeContent.Payment -> emptyList()

        is BarcodeContent.Product, is BarcodeContent.Text -> emptyList()
    }
    val text = if (content is BarcodeContent.Payment) content.destination else content.raw
    return specific + listOf(BarcodeAction.Copy(text), BarcodeAction.Share(content.raw)).filter {
        // A payment request is copyable (its destination) but not shared onwards from here.
        content !is BarcodeContent.Payment || it is BarcodeAction.Copy
    }
}

/**
 * An iCalendar time (`20261008T140000Z`, `20261008T140000`, `20261008`) as epoch milliseconds, or null when it is none of
 * those. A time with a trailing `Z` is UTC; one without is the person's own time zone, which is what a "floating" time
 * means; a bare date is an all-day date, which is UTC midnight of that day (the calendar's own form of an all-day event,
 * whatever the zone of the code or the phone).
 */
internal object IcalTime {
    /**
     * The zone a `TZID` parameter names, or null when there is none or this phone does not know it (a Windows name such as
     * "Eastern Standard Time"): the time is then read in the phone's own zone, as a floating time is (A1c-021).
     */
    fun zoneOf(tzid: String?): ZoneId? = tzid?.takeIf { it.isNotBlank() }?.let { runCatching { ZoneId.of(it.trim()) }.getOrNull() }

    fun parse(text: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val value = text?.trim()?.substringAfterLast(':') ?: return null
        return runCatching {
            when {
                value.length == DATE_LENGTH && value.all { it.isDigit() } -> {
                    date(value).atStartOfDay(ZoneOffset.UTC).toInstant()
                }

                value.length in DATETIME_LENGTH..UTC_DATETIME_LENGTH && value[DATE_LENGTH] == 'T' -> {
                    val utc = value.endsWith('Z')
                    val digits = value.removeSuffix("Z")
                    val dateTime = LocalDateTime.of(
                        date(digits.substring(0, DATE_LENGTH)),
                        java.time.LocalTime.of(
                            digits.substring(TIME_HOUR, TIME_HOUR + 2).toInt(),
                            digits.substring(TIME_HOUR + 2, TIME_HOUR + 4).toInt(),
                            digits.substring(TIME_HOUR + 4, TIME_HOUR + 6).toInt(),
                        ),
                    )
                    if (utc) dateTime.toInstant(ZoneOffset.UTC) else dateTime.atZone(zone).toInstant()
                }

                else -> {
                    return null
                }
            }.toEpochMilli()
        }.getOrNull()
    }

    /** True when the value is a date with no time, which a calendar shows as an all-day event. */
    fun isAllDay(text: String?): Boolean {
        val value = text?.trim()?.substringAfterLast(':') ?: return false
        return value.length == DATE_LENGTH && value.all { it.isDigit() }
    }

    /**
     * The begin and end of an all-day event, both as UTC midnight, which is the form the calendar stores all-day events in. The end
     * is exclusive, as an iCalendar DTEND date is: the midnight the day after the last day. Without an end, the event is one day.
     * Null when the start is not a bare date.
     */
    fun allDayRange(start: String?, end: String?): Pair<Long, Long>? {
        if (!isAllDay(start)) return null
        val begin = parse(start) ?: return null
        val last = parse(end)?.takeIf { it > begin } ?: (begin + DAY_MILLIS)
        return begin to last
    }

    /**
     * The time as a person reads it: the date and time in the person's own zone and language, or the date alone for an
     * all-day event. The code's text is kept when it is not an iCalendar time, so nothing is shown that was not in the code.
     * [sourceZone] is the zone the code wrote the time in (its `TZID`), the person's own when it named none.
     */
    fun display(text: String?, zone: ZoneId = ZoneId.systemDefault(), sourceZone: ZoneId = zone): String? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val millis = parse(value, sourceZone) ?: return value
        // An all-day date is shown from its UTC midnight, so it reads as the same calendar day in any zone.
        val allDay = isAllDay(value)
        val local = java.time.Instant.ofEpochMilli(millis).atZone(if (allDay) ZoneOffset.UTC else zone)
        val format = if (allDay) {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        } else {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        }
        return format.withLocale(Locale.getDefault()).format(local)
    }

    private fun date(digits: String) = LocalDate.of(
        digits.substring(0, 4).toInt(),
        digits.substring(4, 6).toInt(),
        digits.substring(6, 8).toInt(),
    )

    private const val DATE_LENGTH = 8
    private const val DAY_MILLIS = 86_400_000L
    private const val TIME_HOUR = 9
    private const val DATETIME_LENGTH = 15
    private const val UTC_DATETIME_LENGTH = 16
}
