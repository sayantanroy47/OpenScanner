// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import app.openscanner.core.domain.importing.ImportFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The format a folder's walk takes from a name, without opening the file (A11b-025). */
class FormatByNameTest {
    @Test
    fun `the pdf and picture extensions give their formats, in any case`() {
        assertThat(formatByName("Invoice.pdf")).isEqualTo(ImportFormat.PDF)
        assertThat(formatByName("IMG_1.JPG")).isEqualTo(ImportFormat.JPEG)
        assertThat(formatByName("IMG_2.jpeg")).isEqualTo(ImportFormat.JPEG)
        assertThat(formatByName("scan.png")).isEqualTo(ImportFormat.PNG)
        assertThat(formatByName("scan.webp")).isEqualTo(ImportFormat.WEBP)
    }

    @Test
    fun `anything else, and a name with no extension, is unknown`() {
        assertThat(formatByName("notes.txt")).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(formatByName("photo.heic")).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(formatByName("scan")).isEqualTo(ImportFormat.UNKNOWN)
    }
}
