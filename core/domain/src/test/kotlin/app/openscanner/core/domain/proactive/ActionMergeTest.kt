// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ActionMergeTest {
    private val doc = DocumentId("doc-action")

    private fun candidate(key: String, kind: ActionKind = ActionKind.SIGN) = ActionCandidate(
        kind = kind,
        pageIndex = 0,
        literal = key,
        itemKey = key,
        confidence = 0.8f,
    )

    private fun record(id: Long, key: String, state: DueState = DueState.SUGGESTED, reminderAt: Long? = null) = ActionRecord(
        id = id,
        documentId = doc,
        kind = ActionKind.SIGN,
        literal = key,
        itemKey = key,
        pageIndex = 0,
        confidence = 0.8f,
        state = state,
        reminderAt = reminderAt,
    )

    @Test
    fun with_nothing_kept_every_request_is_inserted_and_nothing_is_deleted() {
        val plan = ActionMerge.plan(existing = emptyList(), candidates = listOf(candidate("pleasesign")))

        assertThat(plan.insert.map { it.itemKey }).containsExactly("pleasesign")
        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_request_the_text_still_finds_is_neither_inserted_again_nor_deleted() {
        val plan = ActionMerge.plan(listOf(record(1, "pleasesign")), listOf(candidate("pleasesign")))

        assertThat(plan.insert).isEmpty()
        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_suggestion_the_text_no_longer_finds_is_deleted() {
        val plan = ActionMerge.plan(listOf(record(1, "pleasesign")), emptyList())

        assertThat(plan.delete).containsExactly(1L)
    }

    @Test
    fun a_dismissed_request_the_text_still_finds_is_not_offered_again() {
        val plan = ActionMerge.plan(listOf(record(1, "pleasesign", DueState.DISMISSED)), listOf(candidate("pleasesign")))

        assertThat(plan.insert).isEmpty()
    }

    @Test
    fun a_dismissed_request_the_text_no_longer_finds_is_kept_so_it_stays_dismissed() {
        val plan = ActionMerge.plan(listOf(record(1, "pleasesign", DueState.DISMISSED)), emptyList())

        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_reminder_the_person_set_survives_a_text_that_no_longer_has_the_request() {
        val plan = ActionMerge.plan(listOf(record(1, "pleasesign", DueState.REMINDER_SET, reminderAt = 9L)), emptyList())

        assertThat(plan.delete).isEmpty()
    }

    @Test
    fun a_new_request_is_inserted_beside_an_existing_one_and_only_the_missing_one_is_deleted() {
        val existing = listOf(record(1, "pleasesign"), record(2, "pleasepay"))

        val plan = ActionMerge.plan(existing, listOf(candidate("pleasepay", ActionKind.PAY), candidate("callus", ActionKind.CALL)))

        assertThat(plan.delete).containsExactly(1L)
        assertThat(plan.insert.map { it.itemKey }).containsExactly("callus")
    }
}
