// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewerTabsTest {
    private val a = DocumentId("a")
    private val b = DocumentId("b")
    private val c = DocumentId("c")

    @Test
    fun opening_a_document_makes_it_a_tab_and_brings_it_to_the_front() {
        val tabs = ViewerTabs()

        tabs.open(a)
        tabs.open(b)

        assertThat(tabs.state.value.tabs).containsExactly(a, b).inOrder()
        assertThat(tabs.state.value.active).isEqualTo(b)
    }

    @Test
    fun opening_a_document_that_is_already_a_tab_does_not_repeat_it() {
        val tabs = ViewerTabs()

        tabs.open(a)
        tabs.open(b)
        tabs.open(a)

        assertThat(tabs.state.value.tabs).containsExactly(a, b).inOrder()
        assertThat(tabs.state.value.active).isEqualTo(a)
    }

    @Test
    fun selecting_a_tab_brings_it_to_the_front_and_ignores_unknown_documents() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)

        tabs.select(a)
        tabs.select(c)

        assertThat(tabs.state.value.active).isEqualTo(a)
        assertThat(tabs.state.value.tabs).doesNotContain(c)
    }

    @Test
    fun a_partner_is_always_another_tab_and_not_the_one_in_front() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)

        tabs.setPartner(b)
        assertThat(tabs.state.value.partner).isNull()

        tabs.setPartner(c)
        assertThat(tabs.state.value.partner).isNull()

        tabs.setPartner(a)
        assertThat(tabs.state.value.partner).isEqualTo(a)

        tabs.setPartner(null)
        assertThat(tabs.state.value.partner).isNull()
    }

    @Test
    fun the_panes_are_the_front_tab_and_the_partner_only_on_a_wide_window() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)
        tabs.setPartner(a)

        assertThat(tabs.state.value.panes(wide = true)).containsExactly(b, a).inOrder()
        assertThat(tabs.state.value.panes(wide = false)).containsExactly(b).inOrder()
    }

    @Test
    fun a_partner_is_forgotten_when_it_becomes_the_front_tab() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)
        tabs.setPartner(a)

        tabs.select(a)

        assertThat(tabs.state.value.active).isEqualTo(a)
        assertThat(tabs.state.value.partner).isNull()
    }

    @Test
    fun closing_the_front_tab_brings_the_last_tab_left_to_the_front() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)
        tabs.open(c)

        tabs.close(c)

        assertThat(tabs.state.value.tabs).containsExactly(a, b).inOrder()
        assertThat(tabs.state.value.active).isEqualTo(b)
    }

    @Test
    fun closing_the_partner_leaves_the_front_tab_alone_and_no_partner() {
        val tabs = ViewerTabs()
        tabs.open(a)
        tabs.open(b)
        tabs.setPartner(a)

        tabs.close(a)

        assertThat(tabs.state.value.tabs).containsExactly(b)
        assertThat(tabs.state.value.active).isEqualTo(b)
        assertThat(tabs.state.value.partner).isNull()
    }

    @Test
    fun closing_the_last_tab_leaves_nothing_open() {
        val tabs = ViewerTabs()
        tabs.open(a)

        tabs.close(a)

        assertThat(tabs.state.value.tabs).isEmpty()
        assertThat(tabs.state.value.active).isNull()
        assertThat(tabs.state.value.panes(wide = true)).isEmpty()
    }

    @Test
    fun closing_a_document_that_is_not_open_changes_nothing() {
        val tabs = ViewerTabs()
        tabs.open(a)
        val before = tabs.state.value

        tabs.close(c)

        assertThat(tabs.state.value).isEqualTo(before)
    }
}
