// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.api

import android.content.ComponentName

/**
 * The app's own share history, as Share lists it under "Recent" (Milestone R, R.9, D8).
 *
 * The history is only what this app has shared to: an app the person picked in the system chooser for one of this app's shares.
 * Nothing is read from the system's own ranking. Settings › Sending and backup offers [clear] as one row.
 */
interface RecentShareControl {
    /** Records that the person shared to [component] from this app, as the most recent app. */
    suspend fun record(component: ComponentName)

    /** Forgets every recent app. Share lists none until the person shares again. */
    suspend fun clear()
}
