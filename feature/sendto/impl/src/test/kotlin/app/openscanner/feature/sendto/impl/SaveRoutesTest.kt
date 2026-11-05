// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Where "Save to phone" puts a file (F2): the chosen folder, the system's "Save as" screen for one file, or the picker for several. */
class SaveRoutesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a usable folder is written to, for one file or several`() {
        assertThat(SaveRoutes.choose(folderUsable = true, singleFile = true)).isEqualTo(SaveRoute.CHOSEN_FOLDER)
        assertThat(SaveRoutes.choose(folderUsable = true, singleFile = false)).isEqualTo(SaveRoute.CHOSEN_FOLDER)
    }

    @Test
    fun `with no usable folder, one file asks where it goes`() {
        assertThat(SaveRoutes.choose(folderUsable = false, singleFile = true)).isEqualTo(SaveRoute.ASK_WHERE)
    }

    @Test
    fun `with no usable folder, several files go to the folder picker`() {
        assertThat(SaveRoutes.choose(folderUsable = false, singleFile = false)).isEqualTo(SaveRoute.PICK_FOLDER)
    }

    @Test
    fun `a PDF in one part is one file`() {
        val pdf = temp.newFile("Invoice.pdf")
        assertThat(artifact(path = pdf.absolutePath, parts = 1).isSingleFile()).isTrue()
    }

    @Test
    fun `a folder of page pictures is not one file`() {
        val pages = temp.newFolder("pages")
        assertThat(artifact(path = pages.absolutePath, parts = 1).isSingleFile()).isFalse()
    }

    @Test
    fun `a PDF cut into parts is not one file`() {
        val pdf = temp.newFile("Invoice.pdf")
        assertThat(artifact(path = pdf.absolutePath, parts = 2).isSingleFile()).isFalse()
    }

    private fun artifact(path: String, parts: Int) = ExportArtifact(
        path = path,
        format = ExportFormat.PDF,
        mimeType = "application/pdf",
        sizeBytes = 1L,
        displayName = "Invoice.pdf",
        parts = parts,
    )
}
