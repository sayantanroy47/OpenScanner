// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatermarkImagesTest {
    @Test
    fun `a picture already within the limit is decoded at full size`() {
        assertThat(WatermarkImages.sampleSizeFor(width = 1000, height = 500, maxEdge = 2000)).isEqualTo(1)
    }

    @Test
    fun `a picture twice the limit is decoded at half size, so its longer edge fits`() {
        assertThat(WatermarkImages.sampleSizeFor(width = 4000, height = 3000, maxEdge = 2000)).isEqualTo(2)
    }

    @Test
    fun `the sample size is a power of two that brings the longer edge to the limit or below`() {
        // 8000 / 4 = 2000 fits the limit; 8000 / 8 = 1000 would be smaller than needed.
        assertThat(WatermarkImages.sampleSizeFor(width = 8000, height = 100, maxEdge = 2000)).isEqualTo(4)
    }

    @Test
    fun `a longer edge just over the limit is halved, not left at full size`() {
        assertThat(WatermarkImages.sampleSizeFor(width = 3000, height = 2000, maxEdge = 2000)).isEqualTo(2)
    }

    @Test
    fun `the height counts as much as the width`() {
        // 6000 / 2 = 3000 is still over the limit, so the sample is 4: 6000 / 4 = 1500 fits.
        assertThat(WatermarkImages.sampleSizeFor(width = 300, height = 6000, maxEdge = 2000)).isEqualTo(4)
    }

    @Test
    fun `a limit that is not positive is refused`() {
        assertThat(runCatching { WatermarkImages.sampleSizeFor(10, 10, 0) }.isFailure).isTrue()
    }
}
