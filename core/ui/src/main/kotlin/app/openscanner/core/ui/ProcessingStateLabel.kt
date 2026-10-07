// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openscanner.core.model.ProcessingState

/**
 * The status badge's label (FR-LIB-008).
 *
 * It lives in core:ui because both the library and the document screen show it, so a feature that
 * re-implemented the badge would drift from the others. The resource id is exposed separately so a
 * caller can resolve it inside its own stringResource call, which the Kotlin compiler requires.
 */
fun ProcessingState.statusLabelRes(): Int = when (this) {
    ProcessingState.IDLE -> R.string.os_core_ui_status_idle
    ProcessingState.QUEUED -> R.string.os_core_ui_status_queued
    ProcessingState.PROCESSING -> R.string.os_core_ui_status_processing
    ProcessingState.DONE -> R.string.os_core_ui_status_done
    ProcessingState.FAILED -> R.string.os_core_ui_status_failed
}

/** The badge's label, resolved at composition time. */
@Composable
fun ProcessingState.processingStateLabel(): String = stringResource(statusLabelRes())

/** The tone the badge should use for a state, without core:ui depending on the badge enum. */
enum class BadgeToneHint { NEUTRAL, ACTIVE, SUCCESS, ERROR }

fun ProcessingState.badgeTone(): BadgeToneHint = when (this) {
    ProcessingState.IDLE -> BadgeToneHint.NEUTRAL
    ProcessingState.QUEUED, ProcessingState.PROCESSING -> BadgeToneHint.ACTIVE
    ProcessingState.DONE -> BadgeToneHint.SUCCESS
    ProcessingState.FAILED -> BadgeToneHint.ERROR
}
