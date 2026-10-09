// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import org.junit.Test
import kotlin.test.assertEquals

/** When the first-run screens are shown (M1 1.25-01): once, on a plain launch, and never while the answer is not known. */
class FirstRunDecisionTest {
    @Test
    fun a_fresh_plain_launch_that_has_not_seen_them_shows_them() {
        assertEquals(true, FirstRun.shouldShow(seen = false, askedForARoute = false, restored = false))
    }

    @Test
    fun a_person_who_has_seen_them_never_sees_them_again() {
        assertEquals(false, FirstRun.shouldShow(seen = true, askedForARoute = false, restored = false))
    }

    @Test
    fun a_launch_that_comes_with_something_to_do_goes_there_instead() {
        // A share, a shortcut or the tile: the person asked for something, and the screens wait for the next plain launch.
        assertEquals(false, FirstRun.shouldShow(seen = false, askedForARoute = true, restored = false))
    }

    @Test
    fun a_screen_the_system_brought_back_is_not_started_over() {
        assertEquals(false, FirstRun.shouldShow(seen = false, askedForARoute = false, restored = true))
    }

    @Test
    fun not_knowing_yet_is_not_a_reason_to_show_them() {
        assertEquals(false, FirstRun.shouldShow(seen = null, askedForARoute = false, restored = false))
    }
}
