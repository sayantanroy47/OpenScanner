// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.model.ExpiryState
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Instant

/** A day as the person's locale writes it, in their time zone: "17 Oct 2026" or "Oct 17, 2026". */
internal fun formatDay(instant: Instant): String = DateTimeFormatter
    .ofLocalizedDate(FormatStyle.MEDIUM)
    .withZone(ZoneId.systemDefault())
    .format(java.time.Instant.ofEpochMilli(instant.toEpochMilliseconds()))

/** A calendar day as the person's locale writes it, with no time or zone: the day a suggestion reads from the text. */
internal fun formatLocalDay(day: LocalDate): String = DateTimeFormatter
    .ofLocalizedDate(FormatStyle.MEDIUM)
    .format(day)

/**
 * The millis a date picker is seeded with for a stored expiry. The picker reads its selection as a UTC day, so this is UTC midnight of the
 * calendar day the expiry falls on in the person's zone, which is the day [formatDay] shows for it.
 */
internal fun expiryPickerMillis(expiresAt: Instant): Long {
    val day = java.time.Instant.ofEpochMilli(expiresAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault()).toLocalDate()
    return day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
}

/**
 * The expiry a date picker's selection stores: the start of the picked day in the person's zone. The picker gives UTC midnight of the
 * day, so the day is read in UTC first, and then placed in the person's zone, so the day shown back is the day picked.
 */
internal fun pickedExpiry(pickedMillis: Long): Instant {
    val day = java.time.Instant.ofEpochMilli(pickedMillis).atZone(ZoneOffset.UTC).toLocalDate()
    return Instant.fromEpochMilliseconds(day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
}

/**
 * The line an assignment's expiry reads as, or null when it has no date. The words are chosen by [state], which [ExpiryState.of] judged
 * against the screen's clock, so a page reads one consistent story.
 */
internal fun expiryText(state: ExpiryState, expiresAt: Instant?): ExpiryLine? {
    if (expiresAt == null) return null
    val day = formatDay(expiresAt)
    return when (state) {
        ExpiryState.NONE -> null
        ExpiryState.OK -> ExpiryLine(ExpiryLine.Kind.OK, day)
        ExpiryState.SOON -> ExpiryLine(ExpiryLine.Kind.SOON, day)
        ExpiryState.EXPIRED -> ExpiryLine(ExpiryLine.Kind.EXPIRED, day)
    }
}

/** An expiry date and how it reads: the screen picks the sentence from [kind] and fills it with [day]. */
internal data class ExpiryLine(val kind: Kind, val day: String) {
    enum class Kind { OK, SOON, EXPIRED }
}
