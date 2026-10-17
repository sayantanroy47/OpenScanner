// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.adaptive

import androidx.compose.material3.adaptive.HingeInfo
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.geometry.Rect
import app.openscanner.core.designsystem.layout.OsWindowClass
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The window size the shell provides, built from the window's bounds and the posture the window manager reports. */
class OsWindowSizeTest {
    private val verticalHinge = Rect(left = 500f, top = 0f, right = 520f, bottom = 900f)
    private val horizontalHinge = Rect(left = 0f, top = 440f, right = 1280f, bottom = 460f)

    private fun hinge(bounds: Rect, vertical: Boolean, separating: Boolean) = HingeInfo(
        bounds = bounds,
        isFlat = !separating,
        isVertical = vertical,
        isSeparating = separating,
        isOccluding = !separating,
    )

    @Test
    fun classes_come_from_the_dp_size() {
        val tablet = OsWindowSize.of(widthDp = 1280f, heightDp = 800f, posture = Posture())
        assertEquals(OsWindowClass.EXPANDED, tablet.width)
        assertEquals(OsWindowClass.MEDIUM, tablet.height)
        assertTrue(tablet.isLandscape)
    }

    @Test
    fun a_phone_held_upright_is_compact_and_portrait() {
        val phone = OsWindowSize.of(widthDp = 411f, heightDp = 891f, posture = Posture())
        assertEquals(OsWindowClass.COMPACT, phone.width)
        assertFalse(phone.isLandscape)
        assertFalse(phone.isTabletop)
        assertFalse(phone.hasVerticalHinge)
    }

    @Test
    fun the_compact_default_is_a_phone_so_a_screen_without_a_provider_stays_single_pane() {
        assertEquals(OsWindowClass.COMPACT, OsWindowSize.Compact.width)
        assertEquals(OsWindowClass.COMPACT, OsWindowSize.Compact.height)
        assertFalse(OsWindowSize.Compact.hasVerticalHinge)
    }

    @Test
    fun a_separating_vertical_hinge_is_kept_so_panes_stay_off_it() {
        val posture = Posture(hingeList = listOf(hinge(verticalHinge, vertical = true, separating = true)))
        val size = OsWindowSize.of(widthDp = 1280f, heightDp = 800f, posture = posture)
        assertTrue(size.hasVerticalHinge)
        assertEquals(listOf(verticalHinge), size.verticalHingeBounds)
    }

    @Test
    fun a_horizontal_hinge_is_not_a_vertical_split_and_is_not_kept() {
        val posture = Posture(hingeList = listOf(hinge(horizontalHinge, vertical = false, separating = true)))
        val size = OsWindowSize.of(widthDp = 800f, heightDp = 1280f, posture = posture)
        assertFalse(size.hasVerticalHinge)
    }

    @Test
    fun a_non_separating_hinge_does_not_split_the_window() {
        val posture = Posture(hingeList = listOf(hinge(verticalHinge, vertical = true, separating = false)))
        val size = OsWindowSize.of(widthDp = 1280f, heightDp = 800f, posture = posture)
        assertFalse(size.hasVerticalHinge)
    }

    @Test
    fun a_tabletop_fold_is_reported_so_controls_take_the_bottom_half() {
        val size = OsWindowSize.of(widthDp = 1280f, heightDp = 800f, posture = Posture(isTabletop = true))
        assertTrue(size.isTabletop)
    }

    @Test
    fun a_tabletop_fold_reports_the_bottom_edge_of_its_horizontal_hinge_for_the_controls() {
        val posture = Posture(
            isTabletop = true,
            hingeList = listOf(hinge(horizontalHinge, vertical = false, separating = true)),
        )
        val size = OsWindowSize.of(widthDp = 800f, heightDp = 1280f, posture = posture)
        assertTrue(size.hasTabletopHinge)
        assertEquals(460f, size.tabletopHingeBottomPx)
    }

    @Test
    fun a_tabletop_without_a_known_hinge_keeps_the_bottom_bar_because_there_is_no_split_to_use() {
        val size = OsWindowSize.of(widthDp = 800f, heightDp = 1280f, posture = Posture(isTabletop = true))
        assertFalse(size.hasTabletopHinge)
    }

    @Test
    fun a_flat_window_with_a_horizontal_hinge_is_not_a_tabletop_split() {
        val posture = Posture(hingeList = listOf(hinge(horizontalHinge, vertical = false, separating = true)))
        val size = OsWindowSize.of(widthDp = 800f, heightDp = 1280f, posture = posture)
        assertFalse(size.hasTabletopHinge)
    }
}
