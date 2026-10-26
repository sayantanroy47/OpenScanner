// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import org.junit.Test
import kotlin.test.assertEquals

/** When the first-run screens are shown (M1 1.25-01): once, on a plain launch, and never while the answer is not known. */
class FirstRunDecisionTest {
    @Test
    fun a_fresh_launch_that_has_not_seen_them_shows_them() {
        assertEquals(true, FirstRun.shouldShow(seen = false, restored = false))
    }

    @Test
    fun a_person_who_has_seen_them_never_sees_them_again() {
        assertEquals(false, FirstRun.shouldShow(seen = true, restored = false))
    }

    @Test
    fun a_launch_that_comes_with_something_to_do_still_shows_them_first() {
        // A share, a shortcut or the tile: the screen it asked for waits behind the first-run screens, so they are not skipped.
        assertEquals(true, FirstRun.shouldShow(seen = false, restored = false))
    }

    @Test
    fun a_screen_the_system_brought_back_is_not_started_over() {
        assertEquals(false, FirstRun.shouldShow(seen = false, restored = true))
    }

    @Test
    fun not_knowing_yet_is_not_a_reason_to_show_them() {
        assertEquals(false, FirstRun.shouldShow(seen = null, restored = false))
    }
}
