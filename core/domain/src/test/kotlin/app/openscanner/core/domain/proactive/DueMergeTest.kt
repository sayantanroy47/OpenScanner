// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class DueMergeTest {
    private val nov1 = LocalDate.of(2026, 11, 1)
    private val dec1 = LocalDate.of(2026, 12, 1)

    private fun candidate(kind: DueKind, date: LocalDate) = DueCandidate(
        kind = kind,
        date = date,
        pageIndex = 0,
        literal = date.toString(),
        confidence = 0.8f,
    )

    @Test
    fun with_nothing_kept_every_candidate_is_inserted_and_nothing_is_deleted() {
        val plan = DueMerge.plan(existing = emptyList(), candidates = listOf(candidate(DueKind.DUE, nov1)))

        assertThat(plan.insert.map { it.date }).containsExactly(nov1)
        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_suggestion_the_text_still_finds_is_neither_inserted_again_nor_deleted() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1))

        val plan = DueMerge.plan(existing, listOf(candidate(DueKind.DUE, nov1)))

        assertThat(plan.insert).isEmpty()
        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_suggestion_the_text_no_longer_finds_is_deleted() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1))

        val plan = DueMerge.plan(existing, emptyList())

        assertThat(plan.delete).containsExactly(1L)
    }

    @Test
    fun a_dismissed_date_the_text_still_finds_is_not_offered_again() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1, state = DueState.DISMISSED))

        val plan = DueMerge.plan(existing, listOf(candidate(DueKind.DUE, nov1)))

        assertThat(plan.insert).isEmpty()
    }

    @Test
    fun a_dismissed_date_the_text_no_longer_finds_is_kept_so_it_is_not_offered_if_it_returns() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1, state = DueState.DISMISSED))

        val plan = DueMerge.plan(existing, emptyList())

        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_reminder_the_text_no_longer_finds_is_kept_because_the_person_set_it() {
        val existing = listOf(
            dueRecord(id = 1, kind = DueKind.DUE, date = nov1, state = DueState.REMINDER_SET, reminderAt = 99L),
        )

        val plan = DueMerge.plan(existing, emptyList())

        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_reminder_the_text_still_finds_is_not_set_again() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1, state = DueState.REMINDER_SET))

        val plan = DueMerge.plan(existing, listOf(candidate(DueKind.DUE, nov1)))

        assertThat(plan.insert).isEmpty()
    }

    @Test
    fun a_new_date_is_inserted_beside_an_existing_one_and_only_the_missing_one_is_deleted() {
        val existing = listOf(
            dueRecord(id = 1, kind = DueKind.DUE, date = nov1),
            dueRecord(id = 2, kind = DueKind.DUE, date = dec1),
        )

        val plan = DueMerge.plan(existing, listOf(candidate(DueKind.DUE, dec1), candidate(DueKind.RENEWAL, dec1)))

        assertThat(plan.delete).containsExactly(1L)
        assertThat(plan.insert.map { it.kind }).containsExactly(DueKind.RENEWAL)
    }

    @Test
    fun the_same_date_under_a_different_kind_is_a_different_key() {
        val existing = listOf(dueRecord(id = 1, kind = DueKind.DUE, date = nov1))

        val plan = DueMerge.plan(existing, listOf(candidate(DueKind.EXPIRY, nov1)))

        assertThat(plan.insert.map { it.kind }).containsExactly(DueKind.EXPIRY)
        assertThat(plan.delete).containsExactly(1L)
    }
}
