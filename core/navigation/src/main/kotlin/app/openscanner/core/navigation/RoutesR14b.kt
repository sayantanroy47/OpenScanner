// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/*
 * The convert and import routes of Milestone R (R.14b). The converters themselves are listed in Routes.kt; this file holds the one
 * picker that sits in front of them.
 */

/**
 * "Convert a file" (R.6 gap): one picker for any file. The screen reads the picked file's type and offers the converters that take
 * that type, each opening its own screen with the file already chosen. The converters stay internal destinations.
 */
@Serializable
data object ConvertFileRoute : NavKey
