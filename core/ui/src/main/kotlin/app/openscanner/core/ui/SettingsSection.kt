// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * One section of the Settings screen (ADR-0014).
 *
 * Each feature contributes its own section, so Settings is assembled from contributions and never
 * edited when a feature appears. From v1.1 the same interface carries search keywords so the
 * settings search can find a section by name.
 */
interface SettingsSection {
    /** Stable id, used for state restoration and (later) settings search. */
    val id: String

    /** Lower sorts first. The shell reserves 0–99 for itself. */
    val order: Int

    /** The section's title; a string resource read at composition time. */
    @Composable
    fun title(): String

    /** Optional one-line explanation under the title. */
    @Composable
    fun subtitle(): String? = null

    /** Keywords that should match this section in settings search (v1.1+). */
    val searchKeywords: List<String> get() = emptyList()

    /** The section's content. */
    @Composable
    fun Content(modifier: Modifier)
}
