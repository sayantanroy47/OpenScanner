// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl.importing

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.QualityFlag
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which imported pictures the crop check shows (DT5-A1-02). */
class ImportCheckPagesTest {
    private fun page(id: String, flags: Int = 0, dismissed: Boolean = false) = Page(
        id = PageId(id),
        documentId = DocumentId("d1"),
        index = 0,
        originalPath = "/missing/$id.jpg",
        engineVersion = "",
        qualityFlags = flags,
        qualityDismissed = dismissed,
    )

    private val sure = page("sure")
    private val doubted = page("doubted", QualityFlag.CROP_DOUBTFUL)
    private val looked = page("looked", QualityFlag.CROP_DOUBTFUL, dismissed = true)

    @Test
    fun with_the_check_on_every_picture_is_shown() {
        assertThat(pagesToCheck(listOf(sure, doubted, looked), asked = true)).containsExactly(sure, doubted, looked).inOrder()
    }

    @Test
    fun with_the_check_off_only_a_doubted_outline_is_shown() {
        // A scan kept whole beside a doubted picture used to be shown too, under "No page edge was found".
        assertThat(pagesToCheck(listOf(sure, doubted, looked), asked = false)).containsExactly(doubted)
    }

    @Test
    fun with_the_check_off_and_nothing_doubted_nothing_is_shown() {
        assertThat(pagesToCheck(listOf(sure, looked), asked = false)).isEmpty()
    }
}
