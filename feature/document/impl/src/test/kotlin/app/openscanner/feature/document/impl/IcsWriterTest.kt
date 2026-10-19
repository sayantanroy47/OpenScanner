// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** The calendar file of a due date (RFC 5545): the all-day dates, the UID, the escaping, the folding and the reminder (FR-SND-017). */
class IcsWriterTest {
    private val stamp: Instant = Instant.parse("2026-10-19T08:30:05Z")
    private val date: LocalDate = LocalDate.of(2026, 11, 3)

    private fun unfolded(ics: String): List<String> {
        val out = mutableListOf<String>()
        ics.split("\r\n").dropLast(1).forEach { physical ->
            if (physical.startsWith(" ") && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + physical.substring(1)
            } else {
                out += physical
            }
        }
        return out
    }

    @Test
    fun `a calendar is a VCALENDAR with one VEVENT, with CRLF line endings`() {
        val ics = IcsWriter.allDayEvent("uid-1", date, "Due: Nov 3", "Found", stamp, alarmTrigger = null)

        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n")
        assertThat(ics).contains("PRODID:-//OpenScanner//OpenScanner//EN\r\n")
        assertThat(ics).endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n")
        assertThat(ics.replace("\r\n", "")).doesNotContain("\n")
    }

    @Test
    fun `an all-day event is a DATE on its day that ends the day after`() {
        val lines = unfolded(IcsWriter.allDayEvent("uid-1", date, "Due", "", stamp, alarmTrigger = null))

        assertThat(lines).contains("DTSTART;VALUE=DATE:20261103")
        assertThat(lines).contains("DTEND;VALUE=DATE:20261104")
        assertThat(lines).contains("TRANSP:TRANSPARENT")
    }

    @Test
    fun `the time the file was made is DTSTAMP in UTC`() {
        val lines = unfolded(IcsWriter.allDayEvent("uid-1", date, "Due", "", stamp, alarmTrigger = null))

        assertThat(lines).contains("DTSTAMP:20261019T083005Z")
    }

    @Test
    fun `a reminder is a VALARM with its trigger, and none when there is no trigger`() {
        val withAlarm = unfolded(IcsWriter.allDayEvent("uid-1", date, "Due", "", stamp, alarmTrigger = "-P1D"))
        val without = unfolded(IcsWriter.allDayEvent("uid-1", date, "Due", "", stamp, alarmTrigger = null))

        assertThat(withAlarm).containsAtLeast("BEGIN:VALARM", "ACTION:DISPLAY", "TRIGGER:-P1D", "END:VALARM").inOrder()
        assertThat(withAlarm).containsAtLeast("DESCRIPTION:Due", "END:VEVENT").inOrder()
        assertThat(without.none { it.startsWith("BEGIN:VALARM") }).isTrue()
    }

    @Test
    fun `the summary and the description are escaped`() {
        val lines = unfolded(
            IcsWriter.allDayEvent(
                uid = "uid-1",
                date = date,
                summary = "Renew: passport, ID; no. 9",
                description = "Line one\nline two \\ end",
                stamp = stamp,
                alarmTrigger = null,
            ),
        )

        assertThat(lines).contains("SUMMARY:Renew: passport\\, ID\\; no. 9")
        assertThat(lines).contains("DESCRIPTION:Line one\\nline two \\\\ end")
    }

    @Test
    fun `a long summary is folded at 75 octets and the unfolded text is the same`() {
        val summary = "Renewal due: " + "very long text ".repeat(10)
        val ics = IcsWriter.allDayEvent("uid-1", date, summary, "", stamp, alarmTrigger = null)

        val physical = ics.split("\r\n").filter { it.isNotEmpty() }
        assertThat(physical.all { it.toByteArray(Charsets.UTF_8).size <= 75 }).isTrue()
        assertThat(physical.count { it.startsWith(" ") }).isGreaterThan(0)
        assertThat(unfolded(ics)).contains("SUMMARY:$summary")
    }

    @Test
    fun `a fold never splits a multi-byte character`() {
        val summary = "Échéance " + "日".repeat(40)
        val ics = IcsWriter.allDayEvent("uid-1", date, summary, "", stamp, alarmTrigger = null)

        ics.split("\r\n").filter { it.isNotEmpty() }.forEach { physical ->
            val bytes = physical.toByteArray(Charsets.UTF_8)
            assertThat(bytes.size).isAtMost(75)
            assertThat(bytes.toString(Charsets.UTF_8)).isEqualTo(physical)
        }
        assertThat(unfolded(ics)).contains("SUMMARY:$summary")
    }

    @Test
    fun `the UID is the document id and the date, the same each time`() {
        val first = IcsWriter.uid("doc-42", date)
        val again = IcsWriter.uid("doc-42", date)

        assertThat(first).isEqualTo("doc-42-20261103@openscanner.app")
        assertThat(again).isEqualTo(first)
        assertThat(IcsWriter.uid("doc-42", date.plusDays(1))).isNotEqualTo(first)
        assertThat(IcsWriter.uid("doc-43", date)).isNotEqualTo(first)
    }

    @Test
    fun `a document id with characters an identifier may not hold is made safe`() {
        assertThat(IcsWriter.uid("a b/c:d", date)).isEqualTo("a-b-c-d-20261103@openscanner.app")
    }

    @Test
    fun `the same event is written the same way`() {
        val first = IcsWriter.allDayEvent("uid-1", date, "Due", "Found", stamp, "-P1D")
        val second = IcsWriter.allDayEvent("uid-1", date, "Due", "Found", stamp, "-P1D")

        assertThat(second).isEqualTo(first)
    }
}
