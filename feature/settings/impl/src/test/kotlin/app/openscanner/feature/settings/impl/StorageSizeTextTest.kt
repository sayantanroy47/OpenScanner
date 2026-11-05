// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The storage manager's figures before the first read finishes: a dash, never a zero that looks like an empty library. */
class StorageSizeTextTest {
    private val format: (Long) -> String = { "$it bytes" }

    @Test
    fun `before the first read a size is a dash, not zero bytes`() {
        assertThat(sizeOrDash(loaded = false, bytes = 0L, format = format)).isEqualTo("—")
        assertThat(sizeOrDash(loaded = false, bytes = 987_654L, format = format)).isEqualTo("—")
    }

    @Test
    fun `once loaded a size is the formatted figure, zero included`() {
        assertThat(sizeOrDash(loaded = true, bytes = 0L, format = format)).isEqualTo("0 bytes")
        assertThat(sizeOrDash(loaded = true, bytes = 2_048L, format = format)).isEqualTo("2048 bytes")
    }
}
