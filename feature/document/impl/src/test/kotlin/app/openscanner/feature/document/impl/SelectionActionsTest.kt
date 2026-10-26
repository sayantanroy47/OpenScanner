// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Which of the selection's actions a count offers (R.8, D2): stitching needs two or more pieces, the ID photo one page, and removing
 * glare two to four shots. Delete is not in this rule, because it is always offered.
 */
class SelectionActionsTest {
    @Test
    fun no_selected_page_offers_none_of_the_counted_actions() {
        val actions = SelectionActions(0)
        assertThat(actions.stitch).isFalse()
        assertThat(actions.idPhoto).isFalse()
        assertThat(actions.glare).isFalse()
    }

    @Test
    fun one_page_offers_the_id_photo_and_nothing_that_needs_two() {
        val actions = SelectionActions(1)
        assertThat(actions.idPhoto).isTrue()
        assertThat(actions.stitch).isFalse()
        assertThat(actions.glare).isFalse()
    }

    @Test
    fun two_pages_offer_stitching_and_removing_glare() {
        val actions = SelectionActions(2)
        assertThat(actions.stitch).isTrue()
        assertThat(actions.glare).isTrue()
        assertThat(actions.idPhoto).isFalse()
    }

    @Test
    fun four_shots_still_remove_glare_but_five_do_not() {
        assertThat(SelectionActions(4).glare).isTrue()
        assertThat(SelectionActions(5).glare).isFalse()
    }

    @Test
    fun five_pages_still_stitch_but_offer_no_id_photo() {
        val actions = SelectionActions(5)
        assertThat(actions.stitch).isTrue()
        assertThat(actions.idPhoto).isFalse()
    }
}
