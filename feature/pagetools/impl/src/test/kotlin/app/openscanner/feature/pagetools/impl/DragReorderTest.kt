// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DragReorderTest {
    @Test
    fun `a drag short of a full row moves nothing yet`() {
        assertThat(DragReorder.steps(accumulated = 40f, rowHeight = 64f)).isEqualTo(0)
    }

    @Test
    fun `a drag of one row moves one place down`() {
        assertThat(DragReorder.steps(accumulated = 64f, rowHeight = 64f)).isEqualTo(1)
    }

    @Test
    fun `a drag upward moves places up, and the sign says which way`() {
        assertThat(DragReorder.steps(accumulated = -130f, rowHeight = 64f)).isEqualTo(-2)
    }

    @Test
    fun `the distance short of a row is kept for the next event`() {
        val steps = DragReorder.steps(accumulated = 150f, rowHeight = 64f)

        assertThat(steps).isEqualTo(2)
        assertThat(DragReorder.remainder(accumulated = 150f, rowHeight = 64f, steps = steps)).isEqualTo(22f)
    }

    @Test
    fun `the remainder of an upward drag keeps its sign`() {
        val steps = DragReorder.steps(accumulated = -70f, rowHeight = 64f)

        assertThat(DragReorder.remainder(accumulated = -70f, rowHeight = 64f, steps = steps)).isEqualTo(-6f)
    }
}
