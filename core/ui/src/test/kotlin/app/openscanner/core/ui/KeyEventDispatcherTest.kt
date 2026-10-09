// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Hardware keys go to the screen that is on top, and only while it is there (M1 1.13-04). */
class KeyEventDispatcherTest {
    private val volumeDown = 25

    @Test
    fun a_key_goes_to_the_handler_and_is_taken_when_it_says_so() {
        val dispatcher = KeyEventDispatcher()
        val seen = mutableListOf<Int>()
        dispatcher.register { key ->
            seen += key
            true
        }

        assertThat(dispatcher.dispatch(volumeDown)).isTrue()
        assertThat(seen).containsExactly(volumeDown)
    }

    @Test
    fun a_key_nobody_wants_is_left_to_the_system() {
        val dispatcher = KeyEventDispatcher()
        assertThat(dispatcher.dispatch(volumeDown)).isFalse()

        dispatcher.register { false }
        assertThat(dispatcher.dispatch(volumeDown)).isFalse()
    }

    @Test
    fun the_latest_registration_gets_the_key_and_the_earlier_one_gets_it_back_when_it_leaves() {
        val dispatcher = KeyEventDispatcher()
        val log = mutableListOf<String>()
        dispatcher.register {
            log += "camera"
            true
        }
        val removeSheet = dispatcher.register {
            log += "sheet"
            true
        }

        dispatcher.dispatch(volumeDown)
        removeSheet()
        dispatcher.dispatch(volumeDown)

        assertThat(log).containsExactly("sheet", "camera").inOrder()
    }

    @Test
    fun once_everyone_has_left_the_keys_are_the_systems_again() {
        val dispatcher = KeyEventDispatcher()
        val remove = dispatcher.register { true }

        remove()

        assertThat(dispatcher.dispatch(volumeDown)).isFalse()
    }
}
