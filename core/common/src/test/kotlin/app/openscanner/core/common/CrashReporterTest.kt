// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** The crash report: only with consent, and with nothing a person would not share (M1 1.25-03). */
class CrashReporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var allowed = false
    private var clock = Instant.parse("2026-10-09T09:41:07Z")
    private val handed = mutableListOf<Throwable>()
    private val saved = Thread.getDefaultUncaughtExceptionHandler()

    private fun reporter() = CrashReporter(
        directory = temp.root.resolve("crash"),
        consent = { allowed },
        describe = { listOf("App: OpenScanner 1.0.0 (1000000)", "Android: 16 (API 36)") },
        now = { clock },
    )

    @Before
    fun clean() = RingLog.clear()

    @After
    fun restore() {
        RingLog.clear()
        Thread.setDefaultUncaughtExceptionHandler(saved)
    }

    private fun installed(): CrashReporter {
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> handed += failure }
        return reporter().also { it.install() }
    }

    @Test
    fun with_no_consent_nothing_is_written_and_the_platform_still_hears_of_the_crash() {
        val reporter = installed()
        val failure = IllegalStateException("could not rename Mortgage statement")

        reporter.uncaughtException(Thread.currentThread(), failure)

        assertThat(reporter.reports()).isEmpty()
        assertThat(temp.root.resolve("crash").exists()).isFalse()
        assertThat(handed).containsExactly(failure)
    }

    @Test
    fun with_consent_a_report_is_written_and_the_platform_still_hears_of_the_crash() {
        allowed = true
        val reporter = installed()
        val failure = IllegalStateException("x")

        reporter.uncaughtException(Thread.currentThread(), failure)

        assertThat(reporter.reports()).hasSize(1)
        assertThat(handed).containsExactly(failure)
    }

    @Test
    fun a_report_names_the_classes_and_the_frames_and_not_what_the_messages_said() {
        allowed = true
        RingLog.add('I', "Export", "pdf: 3 pages, 120 bytes")
        val failure = IllegalStateException(
            "could not rename Mortgage statement at /data/user/0/app.openscanner/files/docs/d1",
            java.io.IOException("ana@example.org said no"),
        )

        val text = reporter().write("DefaultDispatcher-worker-1", failure).readText()

        assertThat(text).contains("Exception: java.lang.IllegalStateException")
        assertThat(text).contains("Caused by: java.io.IOException")
        assertThat(text).contains("at app.openscanner.core.common.CrashReporterTest")
        assertThat(text).contains("App: OpenScanner 1.0.0 (1000000)")
        assertThat(text).contains("Time: 2026-10-09T09:41:07Z")
        assertThat(text).contains("pdf: 3 pages, 120 bytes")
        assertThat(text).doesNotContain("Mortgage")
        assertThat(text).doesNotContain("/data/user")
        assertThat(text).doesNotContain("ana@example.org")
    }

    @Test
    fun the_newest_report_is_offered_once_and_stays_until_it_is_deleted() {
        allowed = true
        val reporter = reporter()
        val first = reporter.write("main", RuntimeException())
        clock = clock.plusSeconds(60)
        val second = reporter.write("main", RuntimeException())

        assertThat(reporter.pending()).isEqualTo(second)
        reporter.markOffered(second)
        assertThat(reporter.pending()).isEqualTo(first)
        reporter.markOffered(first)
        assertThat(reporter.pending()).isNull()
        assertThat(reporter.reports()).containsExactly(first, second).inOrder()

        reporter.delete(first)
        assertThat(reporter.reports()).containsExactly(second)
    }

    @Test
    fun only_the_last_three_reports_are_kept() {
        allowed = true
        val reporter = reporter()
        repeat(5) {
            clock = clock.plusSeconds(10)
            reporter.write("main", RuntimeException())
        }

        assertThat(reporter.reports()).hasSize(3)
    }

    @Test
    fun a_failure_while_writing_does_not_hide_the_crash() {
        allowed = true
        val reporter = CrashReporter(
            // A directory that cannot be made: a file stands where it should be.
            directory = temp.newFile("not-a-directory").resolve("crash"),
            consent = { true },
            describe = { emptyList() },
        )
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> handed += failure }
        reporter.install()
        val failure = RuntimeException("boom")

        reporter.uncaughtException(Thread.currentThread(), failure)

        assertThat(handed).containsExactly(failure)
    }
}
