// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class ExitReportsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun the_main_thread_block_is_cut_from_an_anr_trace() {
        val trace = listOf(
            "----- pid 123 at 2026-10-13 -----",
            "\"Signal Catcher\" daemon prio=10",
            "  at a.B.c(B.java:1)",
            "",
            "\"main\" prio=5 tid=1 Sleeping",
            "  at java.lang.Thread.sleep(Native method)",
            "  at app.openscanner.X.y(X.kt:10)",
            "",
            "\"worker\" prio=5",
        )
        assertThat(ExitReports.mainThread(trace)).containsExactly(
            "\"main\" prio=5 tid=1 Sleeping",
            "  at java.lang.Thread.sleep(Native method)",
            "  at app.openscanner.X.y(X.kt:10)",
        ).inOrder()
    }

    @Test
    fun a_trace_without_a_main_thread_gives_nothing() {
        assertThat(ExitReports.mainThread(listOf("\"worker\" prio=5", "  at a.B.c(B.java:1)"))).isEmpty()
    }

    @Test
    fun an_exit_report_says_what_kind_of_ending_and_scrubs_the_description() {
        val reporter = CrashReporter(folder.root, consent = { true }, describe = { listOf("App: test") })
        val file = reporter.writeExit(
            at = Instant.ofEpochMilli(1_000),
            kind = "Native crash",
            description = "signal 11 (SIGSEGV) in /data/app/~~x/lib/arm64/libonnxruntime.so",
            trace = emptyList(),
        )
        val text = file.readText()
        assertThat(text).contains("Ending: Native crash")
        assertThat(text).contains("signal 11 (SIGSEGV)")
        assertThat(text).doesNotContain("/data/app")
        assertThat(text).contains("App: test")
        assertThat(reporter.pending()).isEqualTo(file)
    }
}
