// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

/**
 * The entries the person typed into a field before, newest first (M4 4.1, FR-FRM-002: the toolbar remembers past entries).
 *
 * A list holds each value once, so typing a value again moves it to the front rather than adding a copy. Blank values are never kept,
 * and a value longer than [MAX_LENGTH] is not kept either: a stray paragraph pasted into a field should not fill the suggestions.
 */
object RecentEntries {
    /** How many entries a field keeps. */
    const val MAX: Int = 12

    /** The longest value kept, in characters. */
    const val MAX_LENGTH: Int = 200

    /** [recent] with [value] at the front, once, and the oldest dropped past [MAX]. [value] is trimmed first. */
    fun remember(recent: List<String>, value: String): List<String> {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return recent.take(MAX)
        return (listOf(trimmed) + recent.filter { it != trimmed }).take(MAX)
    }
}
