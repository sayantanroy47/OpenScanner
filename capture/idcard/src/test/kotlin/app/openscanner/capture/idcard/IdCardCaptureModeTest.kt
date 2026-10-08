// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.idcard

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** An ID card is two sides on one sheet at the card's true size (M1 1.7-03). */
class IdCardCaptureModeTest {
    private val mode = IdCardCaptureMode()

    @Test
    fun its_id_is_the_one_the_source_mode_carries() {
        assertThat(mode.id).isEqualTo(SourceMode.ID_CARD.id)
        assertThat(IdCardCaptureMode.MODE_ID).isEqualTo(SourceMode.ID_CARD.id)
    }

    @Test
    fun it_looks_for_a_card_shaped_page_and_asks_for_two_sides() {
        assertThat(mode.preferredAspectRatio).isWithin(0.001f).of(85.6f / 54f)
        assertThat(mode.pagesPerItem).isEqualTo(2)
        assertThat(mode.compositionPaper).isEqualTo(PaperPreset.A4)
        assertThat(mode.info.supportsAutoCapture).isFalse()
    }

    @Test
    fun it_walks_the_person_through_the_two_sides() {
        assertThat(mode.promptKey(0)).isEqualTo(IdCardCaptureMode.PROMPT_FRONT)
        assertThat(mode.promptKey(1)).isEqualTo(IdCardCaptureMode.PROMPT_FLIP)
        assertThat(mode.promptKey(2)).isEqualTo(IdCardCaptureMode.PROMPT_FRONT)
    }

    @Test
    fun a_captured_side_gets_the_card_filter_and_type() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 1)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.ID_CARD)
        assertThat(context.docType).isEqualTo(DocumentType.ID_CARD)
    }

    @Test
    fun front_and_back_go_on_one_sheet_each_at_85_6_by_54_millimetres() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 2)
        val (front, back) = context.pageIds()

        mode.onSessionFinished(context)

        assertThat(context.sheets).hasSize(1)
        val (paper, placements) = context.sheets.single()
        assertThat(paper).isEqualTo(PaperPreset.A4)
        assertThat(placements.map { it.pageId }).containsExactly(front, back).inOrder()
        placements.forEach {
            assertThat(it.widthMm).isEqualTo(85.6f)
            assertThat(it.heightMm).isEqualTo(54f)
            // Centred across the sheet: the same margin on both sides.
            assertThat(it.leftMm).isWithin(0.01f).of((210f - 85.6f) / 2f)
        }
        // The front above the back, a clear gap between them, both inside the sheet.
        assertThat(placements[1].topMm - placements[0].topMm).isWithin(0.01f).of(54f + 20f)
        assertThat(placements[0].topMm).isGreaterThan(0f)
        assertThat(placements[1].topMm + 54f).isLessThan(297f)
    }

    @Test
    fun a_session_of_two_cards_makes_two_sheets() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 4)

        mode.onSessionFinished(context)

        assertThat(context.sheets).hasSize(2)
    }

    @Test
    fun a_front_without_a_back_still_gets_a_sheet() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 1)

        mode.onSessionFinished(context)

        assertThat(context.sheets.single().second).hasSize(1)
    }

    @Test
    fun pages_the_document_already_had_are_not_composed_again() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 3)
        context.baseline += context.pageIds().take(2)

        mode.onSessionFinished(context)

        assertThat(context.sheets).hasSize(1)
        assertThat(context.sheets.single().second.map { it.pageId }).containsExactly(context.pageIds()[2])
    }

    @Test
    fun letter_paper_centres_the_card_on_a_letter_sheet() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 2)

        IdCardCaptureMode(paper = PaperPreset.LETTER).onSessionFinished(context)

        val (paper, placements) = context.sheets.single()
        assertThat(paper).isEqualTo(PaperPreset.LETTER)
        assertThat(placements[0].leftMm).isWithin(0.01f).of((215.9f - 85.6f) / 2f)
    }

    @Test
    fun a_sheet_the_host_could_not_make_leaves_both_pages_alone() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_CARD, initialPages = 2)
        context.canCompose = false
        val before = context.pageIds()

        mode.onSessionFinished(context)

        assertThat(context.pageIds()).isEqualTo(before)
        assertThat(context.removed).isEmpty()
    }
}
