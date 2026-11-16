// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import android.content.Context
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The reminder worker (FR-AI-011): when its time comes it shows exactly the reminder that was queued, and a job with no reminder in
 * it fails rather than showing an empty one.
 *
 * [DueReminderWorker] takes a notifier, so it is not built by the builder's default constructor path. The builder is given the
 * factory that builds it, which is how the app's registry builds it too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class DueReminderWorkerTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val shown = mutableListOf<ReminderData>()

    private fun run(input: Data, store: ProactiveStore? = null, posted: Boolean = true): ListenableWorker.Result {
        val notifier = DueReminderNotifier {
            shown += it
            posted
        }
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = DueReminderWorker(appContext, workerParameters, notifier, store)
        }
        val worker = TestListenableWorkerBuilder.from(context, DueReminderWorker::class.java)
            .setInputData(input)
            .setWorkerFactory(factory)
            .build()
        return worker.startWork().get()
    }

    private fun input(
        id: Long = 7L,
        source: String? = null,
        kind: String = "DUE",
        date: String = "2026-11-01",
        literal: String = "1 Nov",
        document: String? = null,
    ) =
        Data.Builder()
            .putLong(DueReminderWorker.KEY_ID, id)
            .putString(DueReminderWorker.KEY_KIND, kind)
            .putString(DueReminderWorker.KEY_DATE, date)
            .putString(DueReminderWorker.KEY_LITERAL, literal)
            .apply { if (source != null) putString(DueReminderWorker.KEY_SOURCE, source) }
            .apply { if (document != null) putString(DueReminderWorker.KEY_DOCUMENT, document) }
            .build()

    @Test
    fun a_queued_date_reminder_succeeds_and_shows_exactly_what_was_queued() {
        val result = run(input())

        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(shown).containsExactly(
            ReminderData(id = 7L, kind = "DUE", date = "2026-11-01", literal = "1 Nov", source = ReminderSource.DUE),
        )
    }

    @Test
    fun a_queued_request_reminder_is_shown_as_a_request() {
        run(input(source = "ACTION", kind = "", date = "", literal = "Please sign and return the form"))

        assertThat(shown.single().source).isEqualTo(ReminderSource.ACTION)
        assertThat(shown.single().literal).isEqualTo("Please sign and return the form")
    }

    @Test
    fun the_document_a_reminder_came_from_is_passed_on_so_a_tap_opens_it() {
        run(input(document = "doc-42"))

        assertThat(shown.single().documentId).isEqualTo("doc-42")
    }

    @Test
    fun a_job_with_no_reminder_id_fails_and_shows_nothing() {
        val result = run(Data.Builder().putString(DueReminderWorker.KEY_LITERAL, "x").build())

        assertThat(result).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        assertThat(shown).isEmpty()
    }

    @Test
    fun a_shown_date_reminder_is_marked_fired_so_the_list_does_not_read_it_as_still_set() {
        // Without this the date would stay "reminder set" after it had gone off, and a second tap would be refused.
        val store = FakeProactiveStore()
        store.due += DueRecord(
            id = 7L,
            documentId = DocumentId("d1"),
            kind = DueKind.DUE,
            date = LocalDate.of(2026, 11, 1),
            literal = "1 Nov",
            pageIndex = 0,
            confidence = 1f,
            state = DueState.REMINDER_SET,
            reminderAt = 1L,
        )

        run(input(), store)

        assertThat(store.due.single().state).isEqualTo(DueState.FIRED)
        assertThat(store.due.single().reminderAt).isNull()
    }

    @Test
    fun a_reminder_the_phone_did_not_post_is_not_marked_fired() {
        // Notifications denied: the person was never told, so the list must keep reading "reminder set" (R15a-008).
        val store = FakeProactiveStore()
        store.due += DueRecord(
            id = 7L,
            documentId = DocumentId("d1"),
            kind = DueKind.DUE,
            date = LocalDate.of(2026, 11, 1),
            literal = "1 Nov",
            pageIndex = 0,
            confidence = 1f,
            state = DueState.REMINDER_SET,
            reminderAt = 1L,
        )

        val result = run(input(), store, posted = false)

        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(shown).hasSize(1)
        assertThat(store.due.single().state).isEqualTo(DueState.REMINDER_SET)
        assertThat(store.due.single().reminderAt).isEqualTo(1L)
    }

    @Test
    fun a_source_this_build_does_not_know_is_read_as_a_date_reminder() {
        run(input(source = "SOMETHING_NEW"))

        assertThat(shown.single().source).isEqualTo(ReminderSource.DUE)
    }
}
