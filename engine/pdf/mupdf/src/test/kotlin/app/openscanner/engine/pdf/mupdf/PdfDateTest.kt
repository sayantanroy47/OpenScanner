// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The modification date a rewritten PDF carries (A4d-021) is a PDF date in UTC, whatever zone the phone is in. */
class PdfDateTest {
    @Test
    fun the_epoch_is_the_first_second_of_1970_in_utc() {
        assertThat(MuPdfEditor.pdfDate(0L)).isEqualTo("D:19700101000000Z")
    }

    @Test
    fun a_fixed_instant_writes_the_same_date_every_time() {
        // 2026-10-29 14:30:05 UTC.
        val instant = 1_793_284_205_000L

        assertThat(MuPdfEditor.pdfDate(instant)).isEqualTo("D:20261029143005Z")
        assertThat(MuPdfEditor.pdfDate(instant)).isEqualTo(MuPdfEditor.pdfDate(instant))
    }
}
