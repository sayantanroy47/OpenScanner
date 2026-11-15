// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MillimetresTest {
    @Test
    fun `a size a hair under a whole millimetre reads as that millimetre, not one less`() {
        assertThat(millimetres(34.97f)).isEqualTo("35")
        assertThat(millimetres(45.01f)).isEqualTo("45")
        assertThat(millimetres(35f)).isEqualTo("35")
    }
}
