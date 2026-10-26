// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.engine.signature.SignatureBitmap
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the stand-alone maker says after it tried to keep a signature (R.14d2). */
class MakerProblemTest {
    @Test
    fun a_kept_signature_leaves_nothing_to_say() {
        val record = SignatureAssetRecord(id = "a", kind = "SIGNATURE", label = "", widthPx = 2, heightPx = 1, createdAt = 0L)
        val kept = MakeOutcome.Kept(record, SignatureBitmap(width = 2, height = 1, argb = IntArray(2)))
        assertThat(problemOf(kept)).isNull()
    }

    @Test
    fun no_ink_and_an_unreadable_picture_are_said_in_place() {
        assertThat(problemOf(MakeOutcome.NoInk)).isEqualTo(MakerProblem.NO_INK)
        assertThat(problemOf(MakeOutcome.Unreadable)).isEqualTo(MakerProblem.UNREADABLE)
    }
}
