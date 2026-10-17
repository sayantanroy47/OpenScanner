// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowSecurityTest {
    private val tiramisu = 33
    private val beforeTiramisu = 32
    private val oreo = 26

    @Test
    fun `with no lock and no block, the window is ordinary and the recents thumbnail is allowed`() {
        listOf(oreo, beforeTiramisu, tiramisu, 36).forEach { sdk ->
            assertEquals(WindowSecurity(secureFlag = false, recentsScreenshots = true), windowSecurityFor(false, false, sdk))
        }
    }

    @Test
    fun `blocking screenshots sets the secure flag at every API level, and keeps the thumbnail out of recents`() {
        listOf(oreo, beforeTiramisu, tiramisu, 36).forEach { sdk ->
            assertEquals(WindowSecurity(secureFlag = true, recentsScreenshots = false), windowSecurityFor(true, false, sdk))
        }
    }

    @Test
    fun `a lock on API 33 and up switches the recents thumbnail off, and leaves the secure flag alone`() {
        assertEquals(WindowSecurity(secureFlag = false, recentsScreenshots = false), windowSecurityFor(false, true, tiramisu))
        assertEquals(WindowSecurity(secureFlag = false, recentsScreenshots = false), windowSecurityFor(false, true, 36))
    }

    @Test
    fun `a lock below API 33 falls back to the secure flag, which also blocks the thumbnail`() {
        assertEquals(WindowSecurity(secureFlag = true, recentsScreenshots = false), windowSecurityFor(false, true, beforeTiramisu))
        assertEquals(WindowSecurity(secureFlag = true, recentsScreenshots = false), windowSecurityFor(false, true, oreo))
    }

    @Test
    fun `a lock and screenshot blocking together are both on`() {
        assertEquals(WindowSecurity(secureFlag = true, recentsScreenshots = false), windowSecurityFor(true, true, tiramisu))
        assertEquals(WindowSecurity(secureFlag = true, recentsScreenshots = false), windowSecurityFor(true, true, oreo))
    }
}
