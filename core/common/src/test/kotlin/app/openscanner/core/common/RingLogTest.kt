// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** The ring log keeps the last lines and keeps people's files out of them (M1 1.25-02). */
class RingLogTest {
    @Before
    fun empty() = RingLog.clear()

    @After
    fun clean() = RingLog.clear()

    @Test
    fun it_keeps_the_last_four_hundred_lines_and_drops_the_oldest() {
        repeat(RingLog.CAPACITY + 25) { RingLog.add('I', "t", "event $it") }

        val lines = RingLog.snapshot()

        assertThat(lines).hasSize(RingLog.CAPACITY)
        assertThat(lines.first()).endsWith("event 25")
        assertThat(lines.last()).endsWith("event ${RingLog.CAPACITY + 24}")
    }

    @Test
    fun a_line_has_the_time_in_utc_the_level_and_the_tag() {
        RingLog.add('W', "Export", "pdf: 12 pages", at = Instant.parse("2026-10-09T09:41:07.123Z"))

        assertThat(RingLog.snapshot().single()).isEqualTo("2026-10-09T09:41:07.123Z W/Export pdf: 12 pages")
    }

    @Test
    fun paths_and_addresses_in_a_message_are_taken_out() {
        RingLog.add(
            'E',
            "Worker",
            "failed on /data/user/0/app.openscanner/files/docs/d1/p2/original.jpg " +
                "and content://media/external/images/9 for ana@example.org: no space left",
        )

        val line = RingLog.snapshot().single()

        assertThat(line).doesNotContain("/data/user")
        assertThat(line).doesNotContain("content://")
        assertThat(line).doesNotContain("ana@example.org")
        assertThat(line).contains("<path>")
        assertThat(line).contains("<email>")
        assertThat(line).contains("no space left")
    }

    @Test
    fun a_file_name_with_spaces_is_taken_out_whole() {
        assertThat(RingLog.scrub("open /storage/emulated/0/Download/John Smith - Passport.pdf could not be read"))
            .isEqualTo("open <path> could not be read")
        assertThat(RingLog.scrub("see /Android/data/app.openscanner/files/x.jpg now")).isEqualTo("see <path> now")
    }

    @Test
    fun a_slash_in_ordinary_text_is_left_alone() {
        assertThat(RingLog.scrub("export pdf/a: 3 pages, 12 KB/s")).isEqualTo("export pdf/a: 3 pages, 12 KB/s")
    }
}
