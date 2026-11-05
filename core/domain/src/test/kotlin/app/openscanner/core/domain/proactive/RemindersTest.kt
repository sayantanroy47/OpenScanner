// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RemindersTest {
    private val utc = ZoneId.of("UTC")
    private val doc = DocumentId("doc-reminders")

    private fun at(date: LocalDate, hour: Int, zone: ZoneId = utc): Long =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    // ------------------------------------------------------------------ when a reminder fires

    @Test
    fun a_reminder_fires_at_nine_the_day_before_the_date() {
        val date = LocalDate.of(2026, 10, 20)
        val now = at(LocalDate.of(2026, 10, 17), 12)

        assertThat(ReminderPlan.fireAt(date, utc, now)).isEqualTo(at(LocalDate.of(2026, 10, 19), 9))
    }

    @Test
    fun when_the_day_before_has_passed_it_fires_on_the_day_itself_at_nine() {
        val date = LocalDate.of(2026, 10, 19)
        val now = at(LocalDate.of(2026, 10, 19), 8)

        assertThat(ReminderPlan.fireAt(date, utc, now)).isEqualTo(at(LocalDate.of(2026, 10, 19), 9))
    }

    @Test
    fun when_both_times_have_passed_there_is_no_reminder() {
        val date = LocalDate.of(2026, 10, 19)
        val now = at(LocalDate.of(2026, 10, 19), 10)

        assertThat(ReminderPlan.fireAt(date, utc, now)).isNull()
    }

    @Test
    fun the_time_is_nine_in_the_phones_own_zone_not_in_utc() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val date = LocalDate.of(2026, 10, 20)
        val now = at(LocalDate.of(2026, 10, 17), 12, kolkata)

        val fire = ReminderPlan.fireAt(date, kolkata, now)

        assertThat(fire).isEqualTo(at(LocalDate.of(2026, 10, 19), 9, kolkata))
        assertThat(fire).isNotEqualTo(at(LocalDate.of(2026, 10, 19), 9, utc))
    }

    // ------------------------------------------------------------------ setting a reminder

    @Test
    fun a_reminder_set_on_a_tap_is_queued_with_its_delay_and_marked_on_the_date() = runBlocking {
        val store = FakeProactiveStore()
        store.applyDue(doc, DuePlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val due = store.dueOf(doc).single()
        val queue = FakeReminderQueue()
        val now = 1_000L
        val fireAt = now + 3_600_000L

        val set = ReminderScheduler(store, queue).schedule(UserConfirmation.fromTap(), due, fireAt, now)

        assertThat(set).isTrue()
        assertThat(queue.enqueued).hasSize(1)
        val queued = queue.enqueued.single()
        assertThat(queued.name).isEqualTo("due-reminder-${due.id}")
        assertThat(queued.delayMillis).isEqualTo(3_600_000L)
        assertThat(queued.data).isEqualTo(
            ReminderData(id = due.id, kind = "DUE", date = "2026-11-01", literal = "1 Nov 2026", documentId = doc.value),
        )
        val kept = store.dueById(due.id)!!
        assertThat(kept.state).isEqualTo(DueState.REMINDER_SET)
        assertThat(kept.reminderAt).isEqualTo(fireAt)
    }

    @Test
    fun a_reminder_whose_time_has_passed_is_not_set_and_nothing_changes() = runBlocking {
        val store = FakeProactiveStore()
        store.applyDue(doc, DuePlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val due = store.dueOf(doc).single()
        val queue = FakeReminderQueue()

        val set = ReminderScheduler(store, queue).schedule(UserConfirmation.fromTap(), due, fireAt = 500L, now = 1_000L)

        assertThat(set).isFalse()
        assertThat(queue.enqueued).isEmpty()
        assertThat(store.dueById(due.id)!!.state).isEqualTo(DueState.SUGGESTED)
    }

    @Test
    fun setting_the_same_reminder_again_queues_under_the_same_name_so_it_replaces_rather_than_adds(): Unit = runBlocking {
        val store = FakeProactiveStore()
        store.applyDue(doc, DuePlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val due = store.dueOf(doc).single()
        val queue = FakeReminderQueue()
        val scheduler = ReminderScheduler(store, queue)

        scheduler.schedule(UserConfirmation.fromTap(), due, fireAt = 5_000L, now = 1_000L)
        scheduler.schedule(UserConfirmation.fromTap(), due, fireAt = 9_000L, now = 1_000L)

        assertThat(queue.enqueued.map { it.name }.toSet()).containsExactly("due-reminder-${due.id}")
    }

    // ------------------------------------------------------------------ taking it back

    @Test
    fun taking_a_reminder_back_cancels_its_work_and_makes_the_date_a_suggestion_again() = runBlocking {
        val store = FakeProactiveStore()
        store.applyDue(doc, DuePlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)
        val due = store.dueOf(doc).single()
        val queue = FakeReminderQueue()
        val scheduler = ReminderScheduler(store, queue)
        scheduler.schedule(UserConfirmation.fromTap(), due, fireAt = 5_000L, now = 1_000L)

        scheduler.cancel(UserConfirmation.fromTap(), store.dueById(due.id)!!, now = 2_000L)

        assertThat(queue.cancelled).containsExactly("due-reminder-${due.id}")
        val back = store.dueById(due.id)!!
        assertThat(back.state).isEqualTo(DueState.SUGGESTED)
        assertThat(back.reminderAt).isNull()
    }

    // ------------------------------------------------------------------ the one way in

    @Test
    fun the_only_confirmation_is_the_persons_tap() {
        assertThat(UserConfirmation.fromTap().source).isEqualTo(UserConfirmation.Source.TAP)
    }

    @Test
    fun a_reminder_name_is_unique_to_its_due_date() {
        assertThat(ReminderScheduler.workName(7L)).isEqualTo("due-reminder-7")
        assertThat(ReminderScheduler.workName(7L)).isNotEqualTo(ReminderScheduler.workName(8L))
    }

    @Test
    fun suggesting_a_date_queues_nothing_and_schedules_nothing() = runBlocking {
        val store = FakeProactiveStore()
        val queue = FakeReminderQueue()

        store.applyDue(doc, DuePlan(insert = listOf(candidate()), delete = emptyList()), now = 1L)

        assertThat(queue.enqueued).isEmpty()
        assertThat(queue.cancelled).isEmpty()
        assertThat(store.dueOf(doc).single().reminderAt).isNull()
    }

    private fun candidate() = DueCandidate(
        kind = DueKind.DUE,
        date = LocalDate.of(2026, 11, 1),
        pageIndex = 0,
        literal = "1 Nov 2026",
        confidence = 0.8f,
    )
}
