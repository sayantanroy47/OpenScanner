// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.scanning

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/** The scanning settings' auto-capture window (A1-011) and the fields that went with nothing reading them (A1c-015, A1c-017). */
class ScanningSettingsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `a new install waits a second and a half`() {
        assertThat(ScanningSettings.Default.withCurrentDwell().autoCaptureMillis).isEqualTo(1_500)
    }

    @Test
    fun `a window stored at the old default moves to the new one once and a chosen window stays`() {
        val old = json.decodeFromString(ScanningSettings.serializer(), """{"autoCaptureMillis":3200}""")
        val chosen = json.decodeFromString(ScanningSettings.serializer(), """{"autoCaptureMillis":5200}""")

        val moved = old.withCurrentDwell()
        assertThat(moved.autoCaptureMillis).isEqualTo(1_500)
        assertThat(chosen.withCurrentDwell().autoCaptureMillis).isEqualTo(5_200)
        // Once moved, a 3.2 s the person sets afterwards is theirs.
        assertThat(moved.copy(autoCaptureMillis = 3_200).withCurrentDwell().autoCaptureMillis).isEqualTo(3_200)
    }

    @Test
    fun `a file that still holds the removed fields reads as before`() {
        val text = """{"continuationMillis":4000,"defaultModeId":"receipt","defaultFilterId":"bw","rememberTorch":true}"""

        val settings = json.decodeFromString(ScanningSettings.serializer(), text)

        assertThat(settings.defaultFilterId).isEqualTo("bw")
        assertThat(settings.rememberTorch).isTrue()
        assertThat(settings.noticeCodes).isTrue()
    }

    @Test
    fun `a file from before the grid and level were remembered shows the grid off and the level on`() {
        val settings = json.decodeFromString(ScanningSettings.serializer(), """{"autoCapture":true}""")

        assertThat(settings.gridVisible).isFalse()
        assertThat(settings.levelVisible).isTrue()
    }

    @Test
    fun `the grid and level choices survive a write and a read`() {
        val chosen = ScanningSettings(gridVisible = true, levelVisible = false)

        val text = json.encodeToString(ScanningSettings.serializer(), chosen)
        val back = json.decodeFromString(ScanningSettings.serializer(), text)

        assertThat(back.gridVisible).isTrue()
        assertThat(back.levelVisible).isFalse()
    }
}
