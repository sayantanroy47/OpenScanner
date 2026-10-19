// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.barcode

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BarcodeCaptureModeTest {
    private val mode = BarcodeCaptureMode()

    @Test
    fun it_reads_codes_instead_of_taking_a_photograph() {
        assertThat(mode.readsBarcodes).isTrue()
        assertThat(mode.info.supportsAutoCapture).isFalse()
        assertThat(mode.info.defaultDocType).isEqualTo(DocumentType.BARCODE)
    }

    @Test
    fun it_tells_the_person_to_point_the_phone_at_a_code() {
        assertThat(mode.promptKey(0)).isEqualTo("barcode_point")
    }

    @Test
    fun its_id_matches_the_source_mode() {
        assertThat(mode.id).isEqualTo(SourceMode.BARCODE.id)
    }
}
