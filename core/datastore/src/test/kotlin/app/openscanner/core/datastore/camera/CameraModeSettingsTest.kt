// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.camera

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * The camera carousel's store rules (Milestone R, R.10): the five everyday modes by default, and a held mode taking the place
 * of the least used one, with the centred Document mode never leaving.
 */
class CameraModeSettingsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `the carousel starts with the five everyday modes in order`() {
        assertThat(CameraModeSettings.Default.pinnedModes)
            .containsExactly("receipt", "idcard", "document", "book", "barcode")
            .inOrder()
        assertThat(CameraModeSettings.Default.pinHintSeen).isFalse()
    }

    @Test
    fun `a held mode takes the place of the least used mode on the carousel`() {
        val settings = CameraModeSettings(
            modeUses = mapOf("receipt" to 5, "idcard" to 2, "book" to 3, "barcode" to 4),
        ).pinned("table")

        assertThat(settings.pinnedModes).containsExactly("receipt", "table", "document", "book", "barcode").inOrder()
        assertThat(settings.pinHintSeen).isTrue()
    }

    @Test
    fun `the centred Document mode never leaves, however little it is used`() {
        val settings = CameraModeSettings(
            modeUses = mapOf("document" to 0, "receipt" to 9, "idcard" to 9, "book" to 9, "barcode" to 9),
        ).pinned("table")

        assertThat(settings.pinnedModes).contains("document")
        assertThat(settings.pinnedModes).contains("table")
        assertThat(settings.pinnedModes).hasSize(5)
    }

    @Test
    fun `between modes used equally, the one further along the carousel is replaced`() {
        val settings = CameraModeSettings().pinned("table")

        assertThat(settings.pinnedModes).containsExactly("receipt", "idcard", "document", "book", "table").inOrder()
    }

    @Test
    fun `holding a mode already on the carousel changes nothing but the hint`() {
        val before = CameraModeSettings(modeUses = mapOf("receipt" to 1))
        val after = before.pinned("book")

        assertThat(after.pinnedModes).isEqualTo(before.pinnedModes)
        assertThat(after.pinHintSeen).isTrue()
    }

    @Test
    fun `choosing a mode counts one more use for it`() {
        val settings = CameraModeSettings().usedMode("table").usedMode("table").usedMode("book")

        assertThat(settings.modeUses).containsExactly("table", 2, "book", 1)
    }

    @Test
    fun `a store written before the carousel existed reads as the five everyday modes`() {
        val settings = json.decodeFromString<CameraModeSettings>("{}")

        assertThat(settings.pinnedModes).isEqualTo(CameraModeSettings.DEFAULT_PINNED)
        assertThat(settings.modeUses).isEmpty()
    }

    @Test
    fun `the settings survive a round trip through the store's JSON`() {
        val settings = CameraModeSettings().usedMode("table").pinned("table")
        val read = json.decodeFromString<CameraModeSettings>(json.encodeToString(CameraModeSettings.serializer(), settings))

        assertThat(read).isEqualTo(settings)
    }
}
