// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.datastore.camera.CameraModeSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The More modes sheet's groups (Milestone R, R.10, the C1 call): the ten modes the carousel does not hold sit in the four
 * groups the board names, and every registered mode is reachable from one of them.
 */
class CameraModeGroupsTest {
    /** The fifteen modes this build registers, in the order the registry lists them. */
    private val all = listOf(
        "document", "idcard", "receipt", "whiteboard", "book", "book_rtl", "businesscard",
        "passport", "barcode", "textgrab", "photo", "idphoto", "long", "table", "evidence",
    )

    @Test
    fun the_ten_modes_off_the_carousel_sit_in_the_four_groups_the_board_names() {
        val tenOff = all.filter { it !in CameraModeSettings.DEFAULT_PINNED }
        val groups = CameraModeGroups.grouped(tenOff)

        assertThat(groups[ModeGroup.PAPER]).containsExactly("whiteboard", "book_rtl", "long", "table").inOrder()
        assertThat(groups[ModeGroup.CARDS_AND_IDS]).containsExactly("passport", "businesscard", "idphoto").inOrder()
        assertThat(groups[ModeGroup.TEXT_AND_CODES]).containsExactly("textgrab")
        assertThat(groups[ModeGroup.SPECIAL]).containsExactly("evidence", "photo").inOrder()
    }

    @Test
    fun a_mode_moved_off_the_carousel_joins_its_own_group_at_its_place() {
        val groups = CameraModeGroups.grouped(listOf("table", "idcard", "receipt"))

        assertThat(groups[ModeGroup.PAPER]).containsExactly("receipt", "table").inOrder()
        assertThat(groups[ModeGroup.CARDS_AND_IDS]).containsExactly("idcard")
    }

    @Test
    fun every_group_is_present_even_when_empty_so_the_sheet_keeps_its_order() {
        val groups = CameraModeGroups.grouped(emptyList())

        assertThat(groups.keys).containsExactlyElementsIn(ModeGroup.entries).inOrder()
        assertThat(groups.values.all { it.isEmpty() }).isTrue()
    }

    @Test
    fun a_mode_this_build_does_not_describe_is_still_reachable_under_special() {
        val groups = CameraModeGroups.grouped(listOf("hologram", "photo"))

        assertThat(groups[ModeGroup.SPECIAL]).containsExactly("photo", "hologram").inOrder()
    }

    @Test
    fun the_groups_are_listed_in_the_sheets_order() {
        assertThat(ModeGroup.entries).containsExactly(
            ModeGroup.PAPER,
            ModeGroup.CARDS_AND_IDS,
            ModeGroup.TEXT_AND_CODES,
            ModeGroup.SPECIAL,
        ).inOrder()
    }
}
