// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

/**
 * When the first-run screens are shown (M1 1.25-01, FR-UX-012).
 *
 * Only when the person has not been through them, the app was opened the plain way (not by a share, a shortcut or the tile, which
 * come with something to do) and this is a fresh start rather than the system bringing a screen back. Not knowing yet whether they
 * have is not a reason to show them: a launch waits for the answer, which is one small file.
 */
internal object FirstRun {
    fun shouldShow(seen: Boolean?, askedForARoute: Boolean, restored: Boolean): Boolean =
        seen == false && !askedForARoute && !restored
}
