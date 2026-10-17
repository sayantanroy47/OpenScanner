// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

/**
 * The three window classes a screenshot is taken at (FR-UX-008): a compact phone, a medium window (a foldable
 * unfolded, a small tablet) and an expanded landscape window (a tablet, ChromeOS, DeX).
 *
 * [qualifiers] is the size part of Robolectric's configuration. The window size is a qualifier of the activity, so
 * each class is a separate run, not a value set inside one.
 */
enum class TestWindow(val qualifiers: String) {
    COMPACT("w411dp-h891dp"),
    MEDIUM("w700dp-h1000dp"),
    EXPANDED("w1280dp-h800dp-land"),
}
