// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.navigation.FlowKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** "Convert a file" reads a picked file's type from its name first and its MIME type second. */
class ConvertFileKindTest {
    @Test
    fun `a PDF is a PDF by its name or its type`() {
        assertThat(ConvertFileKind.of("scan.pdf", null)).isEqualTo(ConvertFileKind.PDF)
        assertThat(ConvertFileKind.of("download", "application/pdf")).isEqualTo(ConvertFileKind.PDF)
    }

    @Test
    fun `a book named by its extension is read by its own converter even under a generic type`() {
        assertThat(ConvertFileKind.of("novel.epub", "application/octet-stream")).isEqualTo(ConvertFileKind.EPUB)
        assertThat(ConvertFileKind.of("novel.fb2", "application/xml")).isEqualTo(ConvertFileKind.FB2)
        assertThat(ConvertFileKind.of("novel.azw3", "application/octet-stream")).isEqualTo(ConvertFileKind.MOBI)
        assertThat(ConvertFileKind.of("paper.oxps", null)).isEqualTo(ConvertFileKind.XPS)
    }

    @Test
    fun `a comic archive is a comic, whatever its archive type`() {
        assertThat(ConvertFileKind.of("issue.cbz", "application/zip")).isEqualTo(ConvertFileKind.COMIC)
        assertThat(ConvertFileKind.of("issue.cbr", null)).isEqualTo(ConvertFileKind.COMIC)
    }

    @Test
    fun `text, Markdown and HTML are read as their own flows`() {
        assertThat(ConvertFileKind.of("notes.txt", "text/plain")).isEqualTo(ConvertFileKind.PLAIN_TEXT)
        assertThat(ConvertFileKind.of("readme.md", "text/plain")).isEqualTo(ConvertFileKind.MARKDOWN)
        assertThat(ConvertFileKind.of("page.htm", null)).isEqualTo(ConvertFileKind.HTML)
        assertThat(ConvertFileKind.of(null, "text/html; charset=utf-8")).isEqualTo(ConvertFileKind.HTML)
    }

    @Test
    fun `a picture of any image type is an image`() {
        assertThat(ConvertFileKind.of("IMG_0042.JPG", null)).isEqualTo(ConvertFileKind.IMAGE)
        assertThat(ConvertFileKind.of("photo", "image/heic")).isEqualTo(ConvertFileKind.IMAGE)
    }

    @Test
    fun `a TIFF, which Android cannot decode, is named as a file this app cannot convert`() {
        assertThat(ConvertFileKind.of("fax.tif", null)).isEqualTo(ConvertFileKind.UNSUPPORTED)
        assertThat(ConvertFileKind.of("scan", "image/tiff")).isEqualTo(ConvertFileKind.UNSUPPORTED)
        assertThat(convertersFor(ConvertFileKind.of("fax.tiff", "image/tiff"), "content://picked")).isEmpty()
    }

    @Test
    fun `a file neither its name nor its type explains is not converted here`() {
        assertThat(ConvertFileKind.of("archive.7z", "application/x-7z-compressed")).isEqualTo(ConvertFileKind.UNSUPPORTED)
        assertThat(ConvertFileKind.of(null, null)).isEqualTo(ConvertFileKind.UNSUPPORTED)
    }

    @Test
    fun `each text or book kind names the flow it is read by`() {
        assertThat(ConvertFileKind.PLAIN_TEXT.flow).isEqualTo(FlowKind.PLAIN_TEXT)
        assertThat(ConvertFileKind.COMIC.flow).isEqualTo(FlowKind.COMIC)
        assertThat(ConvertFileKind.PDF.flow).isNull()
        assertThat(ConvertFileKind.IMAGE.flow).isNull()
    }
}
