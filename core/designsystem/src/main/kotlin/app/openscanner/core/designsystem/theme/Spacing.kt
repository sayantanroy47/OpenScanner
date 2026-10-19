// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The spacing scale feature screens use between their parts (phase 2.4, the design rule that raw dimensions live in
 * `core:designsystem`).
 *
 * Steps follow the board's rhythm: 4 for a hairline gap, 8 between related controls, 12 and 16 inside a row, 20 and 24 between
 * groups. A screen that needs a value outside this scale adds a step here rather than writing the number inline.
 */
object OsSpacing {
    /** A hairline gap, such as between a label and its field. */
    val xxs: Dp = 4.dp

    /** Between related controls in one group. */
    val xs: Dp = 8.dp

    /** Inside a row, between a label and a value. */
    val sm: Dp = 12.dp

    /** The standard inset of a row's content. */
    val md: Dp = 16.dp

    /** Between rows in a group. */
    val lg: Dp = 20.dp

    /** Between groups. */
    val xl: Dp = 24.dp
}
