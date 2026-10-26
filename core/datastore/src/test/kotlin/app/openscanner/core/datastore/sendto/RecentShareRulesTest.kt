// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.sendto

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The recent share targets' order, cap, dedupe and clear (Milestone R, R.9, D8). */
class RecentShareRulesTest {
    private fun target(app: String, at: Long) = RecentShareTarget("pkg.$app", "pkg.$app.Main", at)

    @Test
    fun `a new share goes to the front of the list`() {
        val list = RecentShareRules.recorded(listOf(target("mail", 2)), target("drive", 3))

        assertThat(list.map { it.packageName }).containsExactly("pkg.drive", "pkg.mail").inOrder()
    }

    @Test
    fun `the same app shared to again moves to the front and is listed once`() {
        val list = RecentShareRules.recorded(listOf(target("mail", 2), target("drive", 1)), target("drive", 3))

        assertThat(list.map { it.packageName }).containsExactly("pkg.drive", "pkg.mail").inOrder()
        assertThat(list.first().lastUsedAt).isEqualTo(3L)
    }

    @Test
    fun `only the four most recent apps are kept, so the fifth pushes out the oldest`() {
        var list = emptyList<RecentShareTarget>()
        listOf("a", "b", "c", "d", "e").forEachIndexed { index, app -> list = RecentShareRules.recorded(list, target(app, index.toLong())) }

        assertThat(list).hasSize(RecentShareRules.SHOWN)
        assertThat(list.map { it.packageName }).containsExactly("pkg.e", "pkg.d", "pkg.c", "pkg.b").inOrder()
    }

    @Test
    fun `shown sorts by last use, drops a duplicate key, and caps the count`() {
        val stored = listOf(target("a", 1), target("b", 5), target("c", 3), target("d", 4), target("e", 2), target("b", 0))

        val shown = RecentShareRules.shown(stored)

        assertThat(shown.map { it.packageName }).containsExactly("pkg.b", "pkg.d", "pkg.c", "pkg.e").inOrder()
    }

    @Test
    fun `clearing leaves nothing recorded`() {
        assertThat(RecentShareRules.cleared()).isEmpty()
    }

    @Test
    fun `two activities of one package are two apps to the chooser`() {
        val main = RecentShareTarget("pkg.mail", "pkg.mail.Main", 1)
        val compose = RecentShareTarget("pkg.mail", "pkg.mail.Compose", 2)

        assertThat(RecentShareRules.recorded(listOf(main), compose)).hasSize(2)
    }
}
