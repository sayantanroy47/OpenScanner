// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.model.FolderId
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Home's row of pinned tiles in its states: a mix of kinds with a live smart-folder count, the arrange mode, and a folder with its pin
 * chip, in every variant of the matrix (M1 plan 1.1-11). Baselines are not recorded in this pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeTilesScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `LockScreenScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val tiles = listOf(
        HomeTileItem(HomeTile("t1", HomeTileKind.SHELF, HomeTile.SHELF_TARGET, 0), title = ""),
        HomeTileItem(HomeTile("t2", HomeTileKind.SMART, "sf-1", 1), title = "Invoices", count = 4),
        HomeTileItem(HomeTile("t3", HomeTileKind.KIT, "k1", 2), title = "Visa for Japan"),
        HomeTileItem(HomeTile("t4", HomeTileKind.PERSON, "p1", 3), title = "Ana"),
        HomeTileItem(HomeTile("t5", HomeTileKind.FOLDER, "f1", 4), title = "Taxes"),
    )

    @Test
    fun homeRowWithMixedTilesAndASmartCount() {
        screenshot.setContent {
            HomeTilesContent(
                state = HomeTilesUiState(tiles = tiles, pinnedFolders = setOf("f1")),
                currentFolder = null,
                onOpenShelf = {},
                onOpenFolder = {},
                onOpenKit = {},
                onOpenPerson = {},
                onOpenSmartFolder = {},
                onAction = {},
            )
        }
        screenshot.capture("home_row_mixed_tiles")
    }

    @Test
    fun homeRowWhileArranging() {
        screenshot.setContent {
            HomeTilesContent(
                state = HomeTilesUiState(tiles = tiles, pinnedFolders = emptySet(), arranging = true),
                currentFolder = null,
                onOpenShelf = {},
                onOpenFolder = {},
                onOpenKit = {},
                onOpenPerson = {},
                onOpenSmartFolder = {},
                onAction = {},
            )
        }
        screenshot.capture("home_row_arranging")
    }

    @Test
    fun homeRowInsideAFolderOffersToPinIt() {
        screenshot.setContent {
            HomeTilesContent(
                state = HomeTilesUiState(tiles = tiles.take(1), pinnedFolders = emptySet()),
                currentFolder = FolderId("f2"),
                onOpenShelf = {},
                onOpenFolder = {},
                onOpenKit = {},
                onOpenPerson = {},
                onOpenSmartFolder = {},
                onAction = {},
            )
        }
        screenshot.capture("home_row_pin_this_folder")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
