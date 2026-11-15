// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.model.TagId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The tag picker's ticks: the person's own ticks hold for the selection they were made on, and the documents' tags otherwise (R09b-019). */
class LibrarySheetsTicksTest {
    private val work = TagId("work")
    private val tax = TagId("tax")

    @Test
    fun before_any_tick_the_picker_shows_the_tags_every_chosen_document_carries() {
        assertThat(ticksShown(edited = false, madeOn = emptySet(), ticks = emptySet(), everyone = setOf(work)))
            .containsExactly(work)
    }

    @Test
    fun a_tick_made_on_the_same_selection_is_kept_when_the_picker_is_drawn_again() {
        // Rotation or process death: the saved ticks come back, against the same tags the selection carries.
        assertThat(ticksShown(edited = true, madeOn = setOf(work), ticks = setOf(tax), everyone = setOf(work)))
            .containsExactly(tax)
    }

    @Test
    fun ticks_made_on_other_tags_start_again_from_what_the_documents_carry() {
        // The counts arrived after the tick was made: the sheet shows what the documents carry, not a stale choice.
        assertThat(ticksShown(edited = true, madeOn = emptySet(), ticks = setOf(tax), everyone = setOf(work)))
            .containsExactly(work)
    }
}
