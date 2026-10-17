// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TypedFaceTest {
    @Test
    fun the_app_face_is_the_default_and_is_slanted_to_read_as_a_quick_hand() {
        assertThat(TypedFace.DEFAULT).isEqualTo(TypedFace.MONA_SANS)
        assertThat(TypedFace.MONA_SANS.skew).isLessThan(0f)
    }

    @Test
    fun the_handwriting_faces_are_already_cursive_and_are_not_slanted_again() {
        assertThat(TypedFace.CAVEAT.skew).isEqualTo(0f)
        assertThat(TypedFace.DANCING_SCRIPT.skew).isEqualTo(0f)
    }

    @Test
    fun all_three_faces_are_offered_in_order() {
        assertThat(TypedFace.entries).containsExactly(TypedFace.MONA_SANS, TypedFace.CAVEAT, TypedFace.DANCING_SCRIPT).inOrder()
    }
}
