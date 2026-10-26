// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ComponentName
import app.openscanner.core.datastore.sendto.RecentShareRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The recent share targets as the settings file keeps them: recorded from a pick, listed once, capped, and cleared (R.9, D8). */
@RunWith(RobolectricTestRunner::class)
class RecentSharesTest {
    private val settings = settingsStore()
    private val recents = RecentShares(settings)

    private fun component(app: String) = ComponentName("pkg.$app", "pkg.$app.Main")

    @Test
    fun `a pick is recorded in the settings, as the component the person chose`() = runBlocking {
        recents.record(component("mail"))

        val stored = settings.get().recentShareTargets
        assertEquals(listOf("pkg.mail/pkg.mail.Main"), stored.map { it.key })
    }

    @Test
    fun `the most recent pick comes first, and the same app picked again is listed once`() = runBlocking {
        recents.record(component("mail"))
        recents.record(component("drive"))
        recents.record(component("mail"))

        val listed = RecentShareRules.shown(settings.get().recentShareTargets).map { it.packageName }
        assertEquals(listOf("pkg.mail", "pkg.drive"), listed)
    }

    @Test
    fun `no more than four recent apps are kept`() = runBlocking {
        listOf("a", "b", "c", "d", "e").forEach { recents.record(component(it)) }

        val stored = settings.get().recentShareTargets
        assertEquals(RecentShareRules.SHOWN, stored.size)
        assertTrue(stored.none { it.packageName == "pkg.a" })
    }

    @Test
    fun `clearing forgets every recent app, and a later pick starts the list again`() = runBlocking {
        recents.record(component("mail"))
        recents.clear()
        assertTrue(settings.get().recentShareTargets.isEmpty())

        recents.record(component("drive"))
        assertEquals(listOf("pkg.drive"), settings.get().recentShareTargets.map { it.packageName })
    }
}
