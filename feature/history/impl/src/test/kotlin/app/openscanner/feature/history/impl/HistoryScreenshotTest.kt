// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * The version history in the variant matrix (FR-LIB-012, phase 5.5): the list with a scan selected, the empty list, a delete waiting
 * for confirmation, and the restore message. Each is drawn from a plain state. Baselines are not recorded in the implementation pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val documentId = DocumentId("doc-1")

    private val versions = listOf(
        VersionRecord(
            id = "v-restore",
            documentId = "doc-1",
            tool = DocumentVersions.TOOL_RESTORE,
            createdAt = 1_729_300_000_000L,
            sizeBytes = 412_000L,
            kind = DocumentVersions.KIND_PDF,
        ),
        VersionRecord(
            id = "v-scan",
            documentId = "doc-1",
            tool = "delete-page",
            createdAt = 1_729_200_000_000L,
            sizeBytes = 18_000L,
            kind = DocumentVersions.KIND_MANIFEST,
        ),
        VersionRecord(
            id = "v-edit",
            documentId = "doc-1",
            tool = "edit-pages",
            createdAt = 1_729_100_000_000L,
            sizeBytes = 1_940_000L,
            kind = DocumentVersions.KIND_PDF,
        ),
    )

    /** A small picture standing in for the first page of a PDF version, so the preview is drawn. */
    private val pageJpeg: ByteArray by lazy {
        val bitmap = createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.LTGRAY)
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun listWithSelectedScan() {
        screenshot.setContent {
            HistoryContent(
                state = HistoryUiState(
                    documentId = documentId,
                    title = "Lease 2026",
                    loading = false,
                    versions = versions,
                    storageBytes = 2_368_000L,
                    selectedId = "v-scan",
                    preview = HistoryPreview.Pages(count = 4),
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("history_list_selected_scan")
    }

    @Test
    fun emptyList() {
        screenshot.setContent {
            HistoryContent(
                state = HistoryUiState(documentId = documentId, title = "Lease 2026", loading = false),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("history_empty")
    }

    @Test
    fun deleteConfirming() {
        screenshot.setContent {
            HistoryContent(
                state = HistoryUiState(
                    documentId = documentId,
                    title = "Lease 2026",
                    loading = false,
                    versions = versions,
                    storageBytes = 2_368_000L,
                    selectedId = "v-edit",
                    preview = HistoryPreview.Page(pageJpeg, widthPx = 120, heightPx = 160),
                    confirmingDelete = true,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("history_delete_confirming")
    }

    @Test
    fun restoreMessage() {
        screenshot.setContent {
            HistoryContent(
                state = HistoryUiState(
                    documentId = documentId,
                    title = "Lease 2026",
                    loading = false,
                    versions = versions,
                    storageBytes = 2_368_000L,
                    message = HistoryMessage.RESTORED,
                    restoredToken = 1L,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("history_restore_message")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
