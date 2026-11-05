// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SavedFileTest {
    @Test
    fun `the folder a saved file is in is named from its document id`() {
        assertThat(folderOf("primary:Download/rental-form (1).docx")).isEqualTo("Download")
        assertThat(folderOf("raw:/storage/emulated/0/Documents/x.pdf")).isEqualTo("Documents")
    }

    @Test
    fun `a file at the top of the storage, an opaque id or no id names no folder`() {
        assertThat(folderOf("primary:rental.docx")).isNull()
        assertThat(folderOf("msf:123")).isNull()
        assertThat(folderOf(null)).isNull()
    }
}
