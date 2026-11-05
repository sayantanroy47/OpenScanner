// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * When a version was made, in the words the rest of the app uses (OsDates): the medium date with its year, then the clock time.
 * The history used the platform's own date format, a fourth way of writing a day beside the library's, the shelves' and the search's.
 */
class VersionStampTest {
    private val afternoon = Instant.parse("2026-10-26T16:57:00Z").toEpochMilli()

    @Test
    fun `a version reads as its medium date with the year, then its clock time`() {
        val stamp = versionStamp(afternoon, Locale.US, ZoneOffset.UTC)

        assertThat(stamp).startsWith("Oct 26, 2026, ")
        assertThat(stamp).contains("4:57")
    }

    @Test
    fun `an old version keeps its year`() {
        val longAgo = Instant.parse("2019-03-02T09:05:00Z").toEpochMilli()

        assertThat(versionStamp(longAgo, Locale.US, ZoneOffset.UTC)).startsWith("Mar 2, 2019, ")
    }

    @Test
    fun `the day is read in the person's own zone`() {
        // 23:30 UTC on the 26th is already the 27th in Tokyo.
        val lateUtc = Instant.parse("2026-10-26T23:30:00Z").toEpochMilli()

        assertThat(versionStamp(lateUtc, Locale.US, ZoneOffset.of("+09:00"))).startsWith("Oct 27, 2026, ")
    }
}
