// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

/**
 * When the first-run screens are shown (M1 1.25-01, FR-UX-012).
 *
 * Only when the person has not been through them and this is a fresh start rather than the system bringing a screen back. A launch
 * that came from a share, a shortcut or the tile still shows them first: the screen it asked for waits until they are done, so the
 * person is not put into a flow they have not been introduced to. Not knowing yet whether they have is not a reason to show them: a
 * launch waits for the answer, which is one small file.
 */
internal object FirstRun {
    fun shouldShow(seen: Boolean?, restored: Boolean): Boolean = seen == false && !restored
}
