// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.data.storage.DocumentUsage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.StorageBreakdown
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
 * The storage manager in its states: a library with its kinds and largest documents, a clean-up that has just freed space, and an empty
 * library, in every variant of the matrix (M1 plan 1.1-11). Baselines are not recorded in this pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorageScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `LockScreenScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val usage = StorageBreakdown(
        originalBytes = 48_000_000L,
        cacheBytes = 9_000_000L,
        textBytes = 2_000_000L,
        versionBytes = 3_000_000L,
        audioBytes = 1_500_000L,
        exportBytes = 12_000_000L,
        otherBytes = 400_000L,
    )

    @Test
    fun storageWithKindsAndLargestDocuments() {
        screenshot.setContent {
            StorageContent(
                state = StorageUiState(
                    loaded = true,
                    usage = usage,
                    largest = listOf(
                        DocumentUsage(DocumentId("d1"), "Annual report", StorageBreakdown(originalBytes = 20_000_000L)),
                        DocumentUsage(
                            DocumentId("d2"),
                            "Holiday photos",
                            StorageBreakdown(originalBytes = 9_000_000L, cacheBytes = 1_000_000L),
                        ),
                    ),
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("storage_kinds_and_largest")
    }

    @Test
    fun storageAfterAClearShowsWhatWasFreed() {
        screenshot.setContent {
            StorageContent(
                state = StorageUiState(loaded = true, usage = usage, freed = 9_000_000L),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("storage_after_clear")
    }

    @Test
    fun storageOfAnEmptyLibrary() {
        screenshot.setContent {
            StorageContent(
                state = StorageUiState(loaded = true),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("storage_empty_library")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
