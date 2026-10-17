// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Reminders for requests that are not dates (FR-AI-011): the same tap rule as a date, and the next morning as the time. */
class ActionRemindersTest {
    private val utc = ZoneId.of("UTC")
    private val doc = DocumentId("doc-request")

    private fun candidate() = ActionCandidate(
        kind = ActionKind.SIGN,
        pageIndex = 0,
        literal = "Please sign and return the form",
        itemKey = "pleasesignandreturntheform",
        confidence = 0.8f,
    )

    private fun at(date: LocalDate, hour: Int): Long = date.atTime(hour, 0).atZone(utc).toInstant().toEpochMilli()

    @Test
    fun the_next_morning_at_nine_is_the_time_a_request_reminder_is_asked_for() {
        val now = at(LocalDate.of(2026, 10, 17), 12)

        assertThat(ReminderPlan.tomorrowAt(now, utc)).isEqualTo(at(LocalDate.of(2026, 10, 18), 9))
    }

    @Test
    fun the_next_morning_is_counted_in_the_phones_zone_not_utc() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        // 23:30 in Kolkata on the 17th is already the 17th in UTC's eyes too; the reminder is for nine on the 18th in Kolkata.
        val now = LocalDate.of(2026, 10, 17).atTime(23, 30).atZone(kolkata).toInstant().toEpochMilli()

        val fire = ReminderPlan.tomorrowAt(now, kolkata)

        assertThat(fire).isEqualTo(LocalDate.of(2026, 10, 18).atTime(9, 0).atZone(kolkata).toInstant().toEpochMilli())
    }

    @Test
    fun a_request_reminder_is_queued_under_its_own_name_with_its_source_and_marked_on_the_request() = runBlocking {
        val store = FakeProactiveStore()
        store.applyActions(doc, ActionPlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val action = store.actionsOf(doc).single()
        val queue = FakeReminderQueue()

        val set = ReminderScheduler(store, queue).scheduleAction(UserConfirmation.fromTap(), action, fireAt = 5_000L, now = 1_000L)

        assertThat(set).isTrue()
        val queued = queue.enqueued.single()
        assertThat(queued.name).isEqualTo("action-reminder-${action.id}")
        assertThat(queued.delayMillis).isEqualTo(4_000L)
        assertThat(queued.data.source).isEqualTo(ReminderSource.ACTION)
        assertThat(queued.data.literal).isEqualTo("Please sign and return the form")
        val kept = store.actionById(action.id)!!
        assertThat(kept.state).isEqualTo(DueState.REMINDER_SET)
        assertThat(kept.reminderAt).isEqualTo(5_000L)
    }

    @Test
    fun a_request_reminder_whose_time_has_passed_is_not_set() = runBlocking {
        val store = FakeProactiveStore()
        store.applyActions(doc, ActionPlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val action = store.actionsOf(doc).single()
        val queue = FakeReminderQueue()

        val set = ReminderScheduler(store, queue).scheduleAction(UserConfirmation.fromTap(), action, fireAt = 500L, now = 1_000L)

        assertThat(set).isFalse()
        assertThat(queue.enqueued).isEmpty()
        assertThat(store.actionById(action.id)!!.state).isEqualTo(DueState.SUGGESTED)
    }

    @Test
    fun taking_a_request_reminder_back_cancels_its_work_and_the_request_is_a_suggestion_again() = runBlocking {
        val store = FakeProactiveStore()
        store.applyActions(doc, ActionPlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val action = store.actionsOf(doc).single()
        val queue = FakeReminderQueue()
        val scheduler = ReminderScheduler(store, queue)
        scheduler.scheduleAction(UserConfirmation.fromTap(), action, fireAt = 5_000L, now = 1_000L)

        scheduler.cancelAction(UserConfirmation.fromTap(), store.actionById(action.id)!!, now = 2_000L)

        assertThat(queue.cancelled).containsExactly("action-reminder-${action.id}")
        val back = store.actionById(action.id)!!
        assertThat(back.state).isEqualTo(DueState.SUGGESTED)
        assertThat(back.reminderAt).isNull()
    }

    @Test
    fun a_request_and_a_date_with_the_same_id_never_share_a_reminder_name() {
        assertThat(ReminderScheduler.actionWorkName(3L)).isNotEqualTo(ReminderScheduler.workName(3L))
    }

    @Test
    fun noticing_a_request_queues_nothing() = runBlocking {
        val store = FakeProactiveStore()
        val queue = FakeReminderQueue()

        store.applyActions(doc, ActionPlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)

        assertThat(queue.enqueued).isEmpty()
        assertThat(store.actionsOf(doc).single().reminderAt).isNull()
    }
}
