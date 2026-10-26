// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.sendto

import kotlinx.serialization.Serializable

/**
 * An app the person has shared to from this app (Milestone R, R.9, D8).
 *
 * It is recorded locally, from the chooser's own answer to this app's share, and never read from the system. Only the component
 * name is kept: the label and the icon are read from the package manager when they are shown, so an app that was renamed or removed
 * is not listed under its old name.
 */
@Serializable
data class RecentShareTarget(
    val packageName: String,
    val className: String,
    /** When the person last shared to it, in epoch milliseconds. */
    val lastUsedAt: Long,
) {
    /** The key that makes two records the same app: its component name. */
    val key: String get() = "$packageName/$className"
}

/**
 * The rules for the recent share targets, kept pure so the stored list and the sheet agree: newest first, one entry per app, and
 * at most [SHOWN] of them.
 */
object RecentShareRules {
    /** How many recent apps Share lists under "Recent" (R.9). */
    const val SHOWN = 4

    /**
     * [current] with [target] at the front. An app already in the list moves to the front rather than appearing twice, and the
     * list is kept to [SHOWN] entries, so the oldest falls out first.
     */
    fun recorded(current: List<RecentShareTarget>, target: RecentShareTarget): List<RecentShareTarget> =
        (listOf(target) + current.filterNot { it.key == target.key }).take(SHOWN)

    /** What the sheet lists: the stored entries newest first, one per app, at most [SHOWN]. */
    fun shown(current: List<RecentShareTarget>): List<RecentShareTarget> =
        current.sortedByDescending { it.lastUsedAt }.distinctBy { it.key }.take(SHOWN)

    /** The list after "Clear recent apps": nothing is recorded until the person shares again. */
    fun cleared(): List<RecentShareTarget> = emptyList()
}
