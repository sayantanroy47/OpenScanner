// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.signature.SignatureKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Fill and sign's signature step: which ways it offers and which it opens on (R.14d2). */
class FillSignatureStepTest {
    private fun choice(id: String, kind: SignatureKind) = FillPictureChoice(assetId = id, kind = kind, label = id, aspect = 2f)

    @Test
    fun with_the_maker_all_three_ways_are_offered() {
        assertThat(SignatureStep.offered(makerAvailable = true))
            .containsExactly(SignatureStep.DRAW, SignatureStep.TYPE, SignatureStep.SAVED).inOrder()
    }

    @Test
    fun without_the_maker_only_the_saved_ones_are_offered() {
        assertThat(SignatureStep.offered(makerAvailable = false)).containsExactly(SignatureStep.SAVED)
    }

    @Test
    fun a_library_with_one_of_the_kind_opens_on_the_saved_ones() {
        val pictures = listOf(choice("a", SignatureKind.SIGNATURE))
        assertThat(SignatureStep.initial(pictures, SignatureKind.SIGNATURE, makerAvailable = true)).isEqualTo(SignatureStep.SAVED)
    }

    @Test
    fun a_library_with_none_of_the_kind_opens_on_draw() {
        val pictures = listOf(choice("a", SignatureKind.SIGNATURE))
        assertThat(SignatureStep.initial(pictures, SignatureKind.INITIALS, makerAvailable = true)).isEqualTo(SignatureStep.DRAW)
    }

    @Test
    fun without_the_maker_it_opens_on_the_saved_ones_even_when_empty() {
        assertThat(SignatureStep.initial(emptyList(), SignatureKind.SIGNATURE, makerAvailable = false)).isEqualTo(SignatureStep.SAVED)
    }

    @Test
    fun only_the_initials_and_signature_tools_place_a_picture() {
        assertThat(FillTool.INITIALS.pictureKind()).isEqualTo(SignatureKind.INITIALS)
        assertThat(FillTool.SIGNATURE.pictureKind()).isEqualTo(SignatureKind.SIGNATURE)
        val others = FillTool.entries - FillTool.INITIALS - FillTool.SIGNATURE
        for (tool in others) assertThat(tool.pictureKind()).isNull()
    }
}
