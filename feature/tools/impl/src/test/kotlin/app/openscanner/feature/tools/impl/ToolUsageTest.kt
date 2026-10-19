// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/** The Recent list's stored form: most recent first, no repeats, a fixed length. */
class ToolUsageTest {
    @Test
    fun `a new use goes to the front`() {
        val usage = ToolUsage(listOf("a", "b")).recorded("c")

        assertThat(usage.recent).containsExactly("c", "a", "b").inOrder()
    }

    @Test
    fun `using a tool again moves it to the front instead of repeating it`() {
        val usage = ToolUsage(listOf("a", "b", "c")).recorded("b")

        assertThat(usage.recent).containsExactly("b", "a", "c").inOrder()
    }

    @Test
    fun `the list is kept to the maximum length, dropping the oldest`() {
        var usage = ToolUsage()
        repeat(ToolUsage.MAX_RECENT + 3) { usage = usage.recorded("tool-$it") }

        assertThat(usage.recent).hasSize(ToolUsage.MAX_RECENT)
        assertThat(usage.recent.first()).isEqualTo("tool-${ToolUsage.MAX_RECENT + 2}")
        assertThat(usage.recent).doesNotContain("tool-0")
    }

    @Test
    fun `an empty usage records the first tool`() {
        assertThat(ToolUsage().recorded("scan.document").recent).containsExactly("scan.document")
    }

    @Test
    fun `the usage survives a round trip through its JSON form`() {
        val json = Json { encodeDefaults = true }
        val usage = ToolUsage(listOf("convert.images-to-pdf", "scan.document"))

        val restored = json.decodeFromString(ToolUsage.serializer(), json.encodeToString(ToolUsage.serializer(), usage))

        assertThat(restored).isEqualTo(usage)
    }

    @Test
    fun `an older settings file without the field reads as an empty list`() {
        val restored = Json { ignoreUnknownKeys = true }.decodeFromString(ToolUsage.serializer(), "{}")

        assertThat(restored.recent).isEmpty()
    }
}
