// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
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

/** Moving pages (M1 1.18-03): the bar over a selection, and the picker of where the pages go. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MovesScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val stamp = Instant.fromEpochMilliseconds(1_760_000_000_000L)
    private val doc = DocumentId("d1")

    private fun page(index: Int) = Page(PageId("p$index"), doc, index, "/none/$index.jpg", engineVersion = "1")

    @Test
    fun selectionBar() {
        val pages = (0 until 3).map(::page)
        val state = DocumentUiState(loading = false, pages = pages, selected = setOf(pages[0].id, pages[1].id))
        screenshot.setContent {
            val glass = rememberGlassState()
            Column(Modifier.fillMaxSize().background(OsTheme.colors.paper)) {
                SelectionBar(state = state, glass = glass, onAction = {}, onMakeIdPhoto = {}, onDeleted = {})
            }
        }
        screenshot.capture("document_selection_bar")
    }

    @Test
    fun moveTargets() {
        val targets = listOf(
            Document(DocumentId("d2"), title = "Tax 2025", pageCount = 12, createdAt = stamp, updatedAt = stamp),
            Document(DocumentId("d3"), title = "Lease", pageCount = 3, createdAt = stamp, updatedAt = stamp),
        )
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                MoveTargets(merge = false, targets = targets, onPick = {})
            }
        }
        screenshot.capture("document_move_targets")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
