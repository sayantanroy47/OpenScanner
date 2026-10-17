// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfActiveContentTest {
    private fun content(
        javascript: Int = 0,
        openAction: Boolean = false,
        launch: Int = 0,
        uri: Int = 0,
        submit: Int = 0,
        executables: Int = 0,
        additional: Int = 0,
        forms: Boolean = false,
    ) = PdfActiveContent(javascript, openAction, launch, uri, submit, executables, additional, forms)

    @Test
    fun a_file_with_nothing_active_has_no_banner() {
        assertThat(content().hasAny).isFalse()
        assertThat(content().runsCode).isFalse()
    }

    @Test
    fun a_link_to_another_address_is_active_content_but_does_not_run_code() {
        val links = content(uri = 3)

        assertThat(links.hasAny).isTrue()
        assertThat(links.runsCode).isFalse()
    }

    @Test
    fun scripts_and_launch_actions_run_code() {
        assertThat(content(javascript = 1).runsCode).isTrue()
        assertThat(content(openAction = true).runsCode).isTrue()
        assertThat(content(launch = 1).runsCode).isTrue()
        assertThat(content(submit = 1).runsCode).isTrue()
        assertThat(content(executables = 1).runsCode).isTrue()
    }

    @Test
    fun forms_and_additional_actions_alone_show_the_banner_without_running_code() {
        assertThat(content(forms = true).hasAny).isTrue()
        assertThat(content(forms = true).runsCode).isFalse()
        assertThat(content(additional = 2).hasAny).isTrue()
    }

    @Test
    fun executable_attachments_are_counted_by_extension_whatever_the_case() {
        val files = listOf(
            PdfAttachment(0, "setup.EXE", "application/octet-stream", 10L),
            PdfAttachment(1, "notes.txt", "text/plain", 4L),
            PdfAttachment(2, "run.ps1", "text/plain", null),
            PdfAttachment(3, "README", "text/plain", 1L),
        )

        assertThat(PdfActiveContent.countExecutables(files)).isEqualTo(2)
    }

    @Test
    fun an_attachment_with_no_extension_is_not_an_executable() {
        assertThat(PdfActiveContent.countExecutables(listOf(PdfAttachment(0, "exe", "x", null)))).isEqualTo(0)
    }
}
