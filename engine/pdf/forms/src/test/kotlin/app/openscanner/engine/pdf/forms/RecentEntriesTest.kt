// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecentEntriesTest {
    @Test
    fun `a new value goes to the front`() {
        assertThat(RecentEntries.remember(listOf("b", "a"), "c")).containsExactly("c", "b", "a").inOrder()
    }

    @Test
    fun `a value typed again moves to the front rather than repeating`() {
        assertThat(RecentEntries.remember(listOf("c", "b", "a"), "a")).containsExactly("a", "c", "b").inOrder()
    }

    @Test
    fun `the value is trimmed before it is kept`() {
        assertThat(RecentEntries.remember(emptyList(), "  Jane  ")).containsExactly("Jane")
    }

    @Test
    fun `a blank value changes nothing`() {
        assertThat(RecentEntries.remember(listOf("a"), "   ")).containsExactly("a")
        assertThat(RecentEntries.remember(emptyList(), "")).isEmpty()
    }

    @Test
    fun `a value too long to be a field entry is not kept`() {
        val long = "x".repeat(RecentEntries.MAX_LENGTH + 1)
        assertThat(RecentEntries.remember(listOf("a"), long)).containsExactly("a")
        val exactly = "y".repeat(RecentEntries.MAX_LENGTH)
        assertThat(RecentEntries.remember(emptyList(), exactly)).containsExactly(exactly)
    }

    @Test
    fun `the oldest entries are dropped past the maximum`() {
        var recent: List<String> = emptyList()
        for (i in 1..(RecentEntries.MAX + 5)) recent = RecentEntries.remember(recent, "v$i")
        assertThat(recent).hasSize(RecentEntries.MAX)
        assertThat(recent.first()).isEqualTo("v${RecentEntries.MAX + 5}")
        assertThat(recent).doesNotContain("v1")
    }

    @Test
    fun `a list longer than the maximum is cut even when nothing is added`() {
        val long = (1..20).map { "e$it" }
        assertThat(RecentEntries.remember(long, "  ")).hasSize(RecentEntries.MAX)
    }
}
