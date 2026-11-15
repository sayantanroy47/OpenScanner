// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore

import app.openscanner.core.datastore.camera.CameraModeSettings
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.datastore.versions.VersionSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.ByteArrayInputStream

/** Values read from a file are brought into the range the screens offer (R12a-002 to R12a-010). */
class SettingsValidationTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** Reads [text] through the same serializer the factory uses, so the validation on read is what is tested. */
    private fun <T> readBack(serializer: kotlinx.serialization.KSerializer<T>, default: T, text: String): T = runBlocking {
        JsonSerializer(serializer, default, json).readFrom(ByteArrayInputStream(text.encodeToByteArray()))
    }

    @Test
    fun scanning_window_hands_free_interval_and_asn_number_are_clamped() {
        val clamped = ScanningSettings(autoCaptureMillis = 0, handsFreeIntervalMillis = 1, nextAsnLabel = -5).validated()

        assertThat(clamped.autoCaptureMillis).isEqualTo(ScanningSettings.AUTO_CAPTURE_RANGE.first)
        assertThat(clamped.handsFreeIntervalMillis).isEqualTo(ScanningSettings.HANDS_FREE_RANGE.first)
        assertThat(clamped.nextAsnLabel).isEqualTo(1L)
    }

    @Test
    fun scanning_values_in_range_are_kept() {
        val valid = ScanningSettings(autoCaptureMillis = 5_200, handsFreeIntervalMillis = 9_000, nextAsnLabel = 42)

        assertThat(valid.validated()).isEqualTo(valid)
    }

    @Test
    fun a_scanning_file_with_an_out_of_range_window_reads_clamped() {
        val read = readBack(ScanningSettings.serializer(), ScanningSettings.Default, """{"autoCaptureMillis":3600000}""")

        assertThat(read.autoCaptureMillis).isEqualTo(ScanningSettings.AUTO_CAPTURE_RANGE.last)
    }

    @Test
    fun camera_carousel_with_a_repeat_and_no_document_is_normalised() {
        val settings = CameraModeSettings(pinnedModes = listOf("receipt", "receipt", "bogus", "idcard", "book", "barcode"))

        val carousel = settings.validated().pinnedModes

        assertThat(carousel).containsNoDuplicates()
        assertThat(carousel).contains(CameraModeSettings.DEFAULT_MODE)
        assertThat(carousel).hasSize(CameraModeSettings.DEFAULT_PINNED.size)
    }

    @Test
    fun camera_carousel_that_already_holds_document_keeps_its_order() {
        val valid = CameraModeSettings(pinnedModes = CameraModeSettings.DEFAULT_PINNED)

        assertThat(valid.validated().pinnedModes).containsExactlyElementsIn(CameraModeSettings.DEFAULT_PINNED).inOrder()
    }

    @Test
    fun camera_negative_use_counts_read_as_zero() {
        val settings = CameraModeSettings(modeUses = mapOf("book" to -4))

        assertThat(settings.validated().modeUses).containsExactly("book", 0)
    }

    @Test
    fun a_version_count_no_row_offers_reads_as_the_default() {
        assertThat(VersionSettings(keep = 0).validated().keep).isEqualTo(VersionSettings.DEFAULT_KEEP)
        assertThat(VersionSettings(keep = -1).validated().keep).isEqualTo(VersionSettings.DEFAULT_KEEP)
        assertThat(VersionSettings(keep = 25).validated().keep).isEqualTo(25)
    }

    @Test
    fun negative_security_counters_read_as_zero() {
        val settings = SecuritySettings(failedAttempts = -1_000_000, lockedUntilEpochMillis = -1L).validated()

        assertThat(settings.failedAttempts).isEqualTo(0)
        assertThat(settings.lockedUntilEpochMillis).isEqualTo(0L)
    }

    @Test
    fun recognition_languages_are_capped_and_de_duplicated() {
        val settings = RecognitionSettings(languageTags = listOf("en", "en", "fr", "", "de", "ja", "ko"))

        assertThat(settings.validated().languageTags).containsExactly("en", "fr", "de").inOrder()
    }

    @Test
    fun a_file_read_through_the_serializer_is_validated() {
        val read = readBack(
            VersionSettings.serializer(),
            VersionSettings.Default,
            """{"keep":7}""",
        )

        assertThat(read.keep).isEqualTo(VersionSettings.DEFAULT_KEEP)
    }
}
