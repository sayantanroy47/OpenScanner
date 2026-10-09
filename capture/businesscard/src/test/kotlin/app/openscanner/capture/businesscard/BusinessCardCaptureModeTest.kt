// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.businesscard

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BusinessCardCaptureModeTest {
    private val mode = BusinessCardCaptureMode()

    @Test
    fun a_captured_card_keeps_its_colour_and_its_own_shape() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.BUSINESS_CARD)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.ID_CARD)
        assertThat(context.docType).isEqualTo(DocumentType.BUSINESS_CARD)
        assertThat(context.pageSize?.preset).isEqualTo(PaperPreset.AUTO)
    }

    @Test
    fun the_aspect_prior_is_85_by_55_and_its_spread_takes_the_american_and_japanese_cards() {
        val prior = mode.preferredAspectRatio!!
        assertThat(prior).isWithin(1e-4f).of(85f / 55f)
        // 3.5 x 2 in is 1.75; 91 x 55 mm is 1.65.
        assertThat(prior * mode.aspectSpread).isAtLeast(1.75f)
        assertThat(prior / mode.aspectSpread).isAtMost(1.4f)
    }

    @Test
    fun its_id_is_the_source_modes_and_it_is_one_page_per_item() {
        assertThat(mode.id).isEqualTo(SourceMode.BUSINESS_CARD.id)
        assertThat(mode.pagesPerItem).isEqualTo(1)
        assertThat(mode.info.defaultDocType).isEqualTo(DocumentType.BUSINESS_CARD)
    }
}
