// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.domain.export.ExportFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The names a library share offers (Milestone R, R.5 fix): each file under its document's title, never its storage name. */
class LibraryShareTest {
    @Test
    fun a_title_becomes_a_pdf_name() {
        assertThat(shareFileNames(listOf("Tax return 2025"), ExportFormat.PDF)).containsExactly("Tax return 2025.pdf")
    }

    @Test
    fun a_name_that_already_ends_in_the_extension_keeps_one() {
        assertThat(shareFileNames(listOf("Invoice.pdf"), ExportFormat.PDF)).containsExactly("Invoice.pdf")
        assertThat(shareFileNames(listOf("Invoice.PDF"), ExportFormat.PDF)).containsExactly("Invoice.pdf")
    }

    @Test
    fun a_dot_inside_a_title_is_kept() {
        assertThat(shareFileNames(listOf("Report v1.2"), ExportFormat.PDF)).containsExactly("Report v1.2.pdf")
    }

    @Test
    fun characters_a_file_system_refuses_are_replaced() {
        assertThat(shareFileNames(listOf("Lease: 3/4 \"final\"?"), ExportFormat.PDF)).containsExactly("Lease 3 4 final.pdf")
    }

    @Test
    fun a_blank_title_is_named_scan() {
        assertThat(shareFileNames(listOf("   "), ExportFormat.PDF)).containsExactly("Scan.pdf")
    }

    @Test
    fun two_files_with_one_name_are_both_listed_under_their_own_numbers() {
        assertThat(shareFileNames(listOf("Invoice", "Invoice", "Invoice"), ExportFormat.PDF))
            .containsExactly("Invoice.pdf", "Invoice (2).pdf", "Invoice (3).pdf")
            .inOrder()
    }

    @Test
    fun names_that_differ_only_in_case_do_not_collide() {
        assertThat(shareFileNames(listOf("Invoice", "invoice.PDF"), ExportFormat.PDF))
            .containsExactly("Invoice.pdf", "invoice (2).pdf")
            .inOrder()
    }

    @Test
    fun a_part_that_is_already_named_keeps_its_name() {
        assertThat(shareFileNames(listOf("Report (1 of 2).pdf", "Report (2 of 2).pdf"), ExportFormat.PDF))
            .containsExactly("Report (1 of 2).pdf", "Report (2 of 2).pdf")
            .inOrder()
    }
}
