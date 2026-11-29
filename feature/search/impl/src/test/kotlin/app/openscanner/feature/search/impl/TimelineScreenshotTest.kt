// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.ui.test.hasText
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.time.Instant

/**
 * The timeline in every variant of the matrix (M6 6.4, FR-LIB-011).
 *
 * Two states get a baseline because they are two layouts: a library with documents in several months, and an empty library.
 * The view model reads a fixed list, so the baseline pins the screen and not the library.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimelineScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SearchScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Before
    fun installMainDispatcher() {
        // The view model collects its list on `viewModelScope`, which runs on `Dispatchers.Main`, and the screenshot lane
        // does not provide one. The list is read before the first frame, so the screen is drawn with its months in place.
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun at(date: LocalDate): Instant =
        Instant.fromEpochMilliseconds(date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli())

    private fun document(id: String, title: String, pages: Int, date: LocalDate) = Document(
        id = DocumentId(id),
        title = title,
        pageCount = pages,
        createdAt = at(date),
        updatedAt = at(date),
    )

    @Test
    fun timelineMonths() {
        val library = listOf(
            document("d1", "IKEA receipt", pages = 1, date = LocalDate.of(2026, 10, 9)),
            document("d2", "Bank statement", pages = 4, date = LocalDate.of(2026, 10, 2)),
            document("d3", "Passport", pages = 2, date = LocalDate.of(2026, 8, 21)),
        )
        val viewModel = TimelineViewModel(flowOf(library), ZoneOffset.UTC)
        screenshot.setContent {
            TimelineScreen(viewModel = viewModel)
        }
        screenshot.capture("timeline_months")
    }

    @Test
    fun timelineEmpty() {
        val viewModel = TimelineViewModel(flowOf(emptyList()), ZoneOffset.UTC)
        screenshot.setContent {
            TimelineScreen(viewModel = viewModel)
        }
        // The screen's state arrives from a flow. Taken before it has, the baseline was a blank page in some runs.
        screenshot.compose.waitUntil(timeoutMillis = 10_000) {
            screenshot.compose.onAllNodes(hasText("Nothing scanned yet")).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot.capture("timeline_empty")
    }

    companion object {
        /** Every theme variant, so the timeline is baselined in each one the way the other search screens are. */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
