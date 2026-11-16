// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The date picker's colours. The chosen day is a fill, so it takes the theme's fill saffron from the Material scheme. Today's ring
 * and the current year are drawn on the sheet itself, where the light themes' saffron would be too pale to read: they keep the
 * dark amber accent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun osDatePickerColors(): DatePickerColors = DatePickerDefaults.colors(
    todayContentColor = OsTheme.colors.accent,
    todayDateBorderColor = OsTheme.colors.accent,
    currentYearContentColor = OsTheme.colors.accent,
)
