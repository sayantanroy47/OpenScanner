// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfPermissionsTest {
    @Test
    fun `a file with no restrictions has every permission bit set`() {
        val bits = PdfPermissions.ALL.toBits()

        listOf(
            PdfPermissions.BIT_PRINT,
            PdfPermissions.BIT_MODIFY,
            PdfPermissions.BIT_COPY,
            PdfPermissions.BIT_ANNOTATE,
            PdfPermissions.BIT_FILL_FORMS,
            PdfPermissions.BIT_ACCESSIBILITY,
            PdfPermissions.BIT_ASSEMBLE,
            PdfPermissions.BIT_PRINT_HIGH_QUALITY,
        ).forEach { bit -> assertThat(bits and bit).isEqualTo(bit) }
    }

    @Test
    fun `a view-only file clears the bits that let someone print, copy, edit, annotate or assemble`() {
        val bits = PdfPermissions.VIEW_ONLY.toBits()

        listOf(
            PdfPermissions.BIT_PRINT,
            PdfPermissions.BIT_MODIFY,
            PdfPermissions.BIT_COPY,
            PdfPermissions.BIT_ANNOTATE,
            PdfPermissions.BIT_FILL_FORMS,
            PdfPermissions.BIT_ASSEMBLE,
            PdfPermissions.BIT_PRINT_HIGH_QUALITY,
        ).forEach { bit -> assertThat(bits and bit).isEqualTo(0) }
    }

    @Test
    fun `the reserved bits are set the way the standard requires`() {
        val bits = PdfPermissions.ALL.toBits()

        assertThat(bits and 0b11).isEqualTo(0)
        assertThat(bits and 0xC0).isEqualTo(0xC0)
        assertThat(bits and 0xFFFFF000.toInt()).isEqualTo(0xFFFFF000.toInt())
    }

    @Test
    fun `permissions survive a round trip through their bits`() {
        val combinations = listOf(
            PdfPermissions.ALL,
            PdfPermissions.VIEW_ONLY,
            PdfPermissions(print = true, copy = false, modify = true, annotate = false),
            PdfPermissions(fillForms = false, assemble = false, printHighQuality = false),
            PdfPermissions(accessibility = false),
        )

        for (permissions in combinations) {
            assertThat(PdfPermissions.fromBits(permissions.toBits())).isEqualTo(permissions)
        }
    }

    @Test
    fun `a single switch changes a single bit`() {
        val withoutPrint = PdfPermissions(print = false).toBits()

        assertThat(PdfPermissions.ALL.toBits() xor withoutPrint).isEqualTo(PdfPermissions.BIT_PRINT)
    }

    @Test
    fun `reading bits that grant nothing gives no permission`() {
        assertThat(PdfPermissions.fromBits(0)).isEqualTo(
            PdfPermissions(
                print = false,
                modify = false,
                copy = false,
                annotate = false,
                fillForms = false,
                accessibility = false,
                assemble = false,
                printHighQuality = false,
            ),
        )
    }

    @Test
    fun `the encryption codes are MuPDF's numbering`() {
        assertThat(PdfEncryption.NONE).isEqualTo(1)
        assertThat(PdfEncryption.AES_256).isEqualTo(5)
    }

}
