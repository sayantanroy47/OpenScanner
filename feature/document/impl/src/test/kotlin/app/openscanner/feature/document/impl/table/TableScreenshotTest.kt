// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.table

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.ocr.table.Table
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The table screen's two shapes in every variant of the matrix (M1 1.22-02): a table with a cell selected, and no table. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TableScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun tableWithSelectedCell() {
        val grid = listOf(
            listOf("Item", "Qty", "Price"),
            listOf("Cable", "3", "4.50"),
            listOf("Adapter", "12", "9.00"),
            listOf("Total", "15", "13.50"),
        )
        screenshot.setContent {
            TableContent(
                state = TableUiState(
                    loading = false,
                    tables = listOf(Table.of(grid).copy(ruled = true)),
                    selected = CellRef(1, 1),
                ),
                onAction = {},
                onBack = {},
                onShare = {},
            )
        }
        screenshot.capture("table_with_selected_cell")
    }

    /** A page with two tables: the picker over the toolbar, the second one shown (M1 1.22-01). */
    @Test
    fun twoTables() {
        val first = Table.of(listOf(listOf("Item", "Qty"), listOf("Cable", "3")))
        val second = Table.of(listOf(listOf("Date", "Amount"), listOf("2 May", "40.00"), listOf("9 May", "12.50")))
        screenshot.setContent {
            TableContent(
                state = TableUiState(
                    loading = false,
                    tables = listOf(first, second),
                    tableIndex = 1,
                    selected = CellRef(0, 0),
                ),
                onAction = {},
                onBack = {},
                onShare = {},
            )
        }
        screenshot.capture("table_two_tables")
    }

    @Test
    fun noTable() {
        screenshot.setContent {
            TableContent(
                state = TableUiState(loading = false, empty = true),
                onAction = {},
                onBack = {},
                onShare = {},
            )
        }
        screenshot.capture("table_none")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
