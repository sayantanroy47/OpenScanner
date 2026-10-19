// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.model.Document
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
import kotlin.time.Instant

/**
 * The document details sheet with its new entry, Notes, voice notes and links, and its storage figures (M2 6.6, FR-LIB-013, FR-LIB-014),
 * in every variant of the matrix (M1 plan 1.1-11). The figures are shown once the sheet has read them; before that the rows are absent.
 * Baselines are not recorded in this pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailsNotesStorageScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `LockScreenScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val stamp = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private val document = Document(
        id = DocumentId("d1"),
        title = "Lease agreement",
        pageCount = 4,
        sizeBytes = 6_000_000L,
        createdAt = stamp,
        updatedAt = stamp,
    )

    @Test
    fun detailsWithTheNotesEntryAndNoStorageYet() {
        screenshot.setContent {
            DetailsContent(
                document = document,
                onRename = {},
                onFields = {},
                onMerge = {},
                onInsertFile = {},
                onDelete = {},
                onSplit = {},
                onColor = {},
                onOpenNotes = {},
            )
        }
        screenshot.capture("details_notes_entry")
    }

    @Test
    fun detailsWithTheStorageFiguresRead() {
        screenshot.setContent {
            DetailsContent(
                document = document,
                onRename = {},
                onFields = {},
                onMerge = {},
                onInsertFile = {},
                onDelete = {},
                onSplit = {},
                onColor = {},
                onOpenNotes = {},
                storage = StorageBreakdown(
                    originalBytes = 5_500_000L,
                    cacheBytes = 400_000L,
                    textBytes = 90_000L,
                    versionBytes = 0L,
                    audioBytes = 120_000L,
                ),
            )
        }
        screenshot.capture("details_storage_read")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
