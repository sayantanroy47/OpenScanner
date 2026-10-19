// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.recipe.steps.MakeSearchableStepExecutor
import app.openscanner.core.domain.recipe.steps.choiceProblem
import app.openscanner.engine.pdf.searchable.SearchableMode
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.io.File

/** The make-searchable step (phase 5.5, FR-OCR-015): its modes, its settings check, and how the use case's answer becomes an outcome. */
class SearchableStepTest {
    @Test
    fun `no mode means only the pages with no text are read`() {
        assertThat(MakeSearchableStepExecutor.modeOf(JsonObject(emptyMap()))).isEqualTo(SearchableMode.SKIP_PAGES_WITH_TEXT)
    }

    @Test
    fun `each named mode maps to its engine mode and an unknown name maps to nothing`() {
        assertThat(MakeSearchableStepExecutor.modeOf(params("skipText"))).isEqualTo(SearchableMode.SKIP_PAGES_WITH_TEXT)
        assertThat(MakeSearchableStepExecutor.modeOf(params("redoBad"))).isEqualTo(SearchableMode.REDO_BAD_LAYER)
        assertThat(MakeSearchableStepExecutor.modeOf(params("force"))).isEqualTo(SearchableMode.FORCE)
        assertThat(MakeSearchableStepExecutor.modeOf(params("everything"))).isNull()
    }

    @Test
    fun `a mode is checked against the modes the step accepts`() {
        val modes = MakeSearchableStepExecutor.MODES
        assertThat(params("everything").choiceProblem("mode", modes)).isEqualTo("mode must be one of skipText, redoBad, force")
        assertThat(params("force").choiceProblem("mode", modes)).isNull()
        assertThat(JsonObject(emptyMap()).choiceProblem("mode", modes)).isNull()
    }

    @Test
    fun `a document that was made searchable, or already had its text, succeeds`() {
        val done = SearchableResult.Done(
            pagesRead = listOf(0, 2),
            pagesKept = 1,
            garbledPages = emptyList(),
            failedPages = emptyList(),
            sidecars = emptyList<File>(),
        )
        assertThat(MakeSearchableStepExecutor.outcomeOf(done)).isEqualTo(StepOutcome.Succeeded())
        assertThat(MakeSearchableStepExecutor.outcomeOf(SearchableResult.NothingToDo)).isEqualTo(StepOutcome.Succeeded())
    }

    @Test
    fun `a missing recognizer reports the OCR reason and any other failure reports the searchable reason`() {
        assertThat(MakeSearchableStepExecutor.outcomeOf(SearchableResult.Failed("ocr_unavailable")))
            .isEqualTo(StepOutcome.Failed(MakeSearchableStepExecutor.REASON_OCR_UNAVAILABLE))
        assertThat(MakeSearchableStepExecutor.outcomeOf(SearchableResult.Failed("write_failed")))
            .isEqualTo(StepOutcome.Failed(MakeSearchableStepExecutor.REASON_SEARCHABLE_FAILED))
    }

    private fun params(mode: String): JsonObject = JsonObject(mapOf("mode" to JsonPrimitive(mode)))
}
