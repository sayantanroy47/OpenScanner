// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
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
 * The Tools stop in every variant of the matrix (M1 plan 1.1-11, R.6): the jobs, the grouped list with its Recent row, the
 * search with no match, and the document chooser.
 *
 * The screen is drawn from a plain [ToolsUiState] built from the real descriptors, so the baseline shows what the person sees.
 * Baselines are not recorded in the implementation pass; the orchestrator's build records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val tools: List<ToolDescriptor> = listOf(
        DocumentScanTool(),
        ReceiptScanTool(),
        ImportTool(),
        ExportTool(),
        ImagesToPdfPlaceholderTool(),
    )

    private fun state(query: String = "", choosing: ToolDescriptor? = null) = ToolsUiState(
        query = query,
        sections = ToolsCatalog.sectionsOf(tools),
        jobs = ToolsCatalog.jobsOf(tools),
        advanced = ToolsCatalog.advancedOf(tools),
        everything = ToolsCatalog.searchable(tools),
        recent = ToolsCatalog.recentOf(listOf("scan.receipt"), tools),
        choosing = choosing,
        documents = if (choosing == null) emptyList() else listOf(sampleDocument()),
    )

    @Test
    fun toolsGrouped() {
        screenshot.setContent { ToolsContent(state = state(), onAction = {}, onBack = null, onOpenRoute = {}) }
        screenshot.capture("tools_grouped")
    }

    @Test
    fun toolsNoMatch() {
        screenshot.setContent { ToolsContent(state = state(query = "zzz"), onAction = {}, onBack = null, onOpenRoute = {}) }
        screenshot.capture("tools_no_match")
    }

    @Test
    fun toolsChooseDocument() {
        screenshot.setContent {
            ToolsContent(state = state(choosing = ExportTool()), onAction = {}, onBack = null, onOpenRoute = {})
        }
        screenshot.capture("tools_choose_document")
    }

    private fun sampleDocument() = Document(
        id = DocumentId("sample"),
        title = "Lease agreement",
        pageCount = 4,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

/**
 * A tool in the Start a PDF group, so the screenshot shows a second group. The real Images to PDF descriptor lives in
 * `feature:convert:impl`, which this module may not depend on, so the stand-in has the same shape and no behaviour. Its
 * words are this module's own, which is why the hub's Convert heading is what it names.
 */
private class ImagesToPdfPlaceholderTool : ToolDescriptor {
    override val id: String = "convert.images-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_tools_impl_group_start
    override val subtitleRes: Int = R.string.os_feature_tools_impl_stop_subtitle
    override val icon: ImageVector = OsIcons.Pages

    override fun routeFor(documentId: String?): NavKey? = null
}
