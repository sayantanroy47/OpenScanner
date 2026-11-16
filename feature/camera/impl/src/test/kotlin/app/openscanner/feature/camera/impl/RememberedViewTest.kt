// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.model.CaptureSession
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

class RememberedViewTest {
    private val session = CaptureSession(
        documentId = DocumentId("draft"),
        modeId = SourceMode.DOCUMENT,
        startedAt = Instant.fromEpochSeconds(0),
    )

    @Test
    fun a_session_takes_the_grid_and_level_last_chosen_in_settings() {
        val chosen = session.withRememberedView(ScanningSettings(gridVisible = true, levelVisible = false))

        assertThat(chosen.gridVisible).isTrue()
        assertThat(chosen.levelVisible).isFalse()
    }

    @Test
    fun a_session_takes_the_shutter_sound_chosen_in_settings() {
        val quiet = session.withRememberedView(ScanningSettings(shutterSound = false))

        assertThat(quiet.shutterSoundEnabled).isFalse()
    }

    @Test
    fun a_session_made_before_settings_are_read_keeps_its_own_defaults() {
        assertThat(session.withRememberedView(null)).isEqualTo(session)
    }

    @Test
    fun the_defaults_are_grid_off_and_level_on() {
        val fresh = session.withRememberedView(ScanningSettings())

        assertThat(fresh.gridVisible).isFalse()
        assertThat(fresh.levelVisible).isTrue()
    }
}
