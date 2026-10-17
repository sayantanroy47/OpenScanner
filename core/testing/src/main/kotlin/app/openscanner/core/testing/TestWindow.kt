// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

/**
 * The window a screenshot is taken at (FR-UX-008): the three window classes, and a foldable half open on a table.
 *
 * A compact phone, a medium window (a foldable unfolded, a small tablet), an expanded landscape window (a tablet,
 * ChromeOS, DeX), and a tabletop fold: a medium window whose posture has a horizontal hinge across its middle, so the
 * top half is the screen and the bottom half is for controls.
 *
 * [qualifiers] is the size part of Robolectric's configuration. The window size is a qualifier of the activity, so
 * each one is a separate run, not a value set inside one. [tabletop] is not a qualifier: the posture is provided by the
 * screenshot rule, because Robolectric reports no folding feature.
 */
enum class TestWindow(val qualifiers: String, val tabletop: Boolean = false) {
    COMPACT("w411dp-h891dp"),
    MEDIUM("w700dp-h1000dp"),
    EXPANDED("w1280dp-h800dp-land"),
    TABLETOP("w700dp-h1000dp", tabletop = true),
    ;

    companion object {
        /**
         * The three window classes. Layouts that do not depend on posture are taken at these; the tabletop is taken
         * where it matters.
         */
        val windowClasses: List<TestWindow> = listOf(COMPACT, MEDIUM, EXPANDED)
    }
}
