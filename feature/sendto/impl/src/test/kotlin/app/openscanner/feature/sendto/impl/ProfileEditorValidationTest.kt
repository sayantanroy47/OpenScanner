// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.feature.sendto.api.DestinationIds
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The profile editor's checks (M7 phase 7.1, FR-SND-008): a problem is named only where the person can fix it, and nothing else is refused. */
class ProfileEditorValidationTest {
    private val folder = ScriptedDestination(id = DestinationIds.FOLDER)

    private fun draft(
        name: String = "Accounts",
        destination: String? = DestinationIds.FOLDER,
        subfolder: String = "",
        format: ExportFormat = ExportFormat.PDF,
        template: String = "",
        password: String = "",
    ) = ProfileDraft(
        name = name,
        destinationId = destination,
        subfolder = subfolder,
        format = format.id,
        namingTemplate = template,
        password = password,
    )

    @Test
    fun `a profile switched away from PDF keeps its saved password, and only Remove deletes it`() {
        // A10b-101: the password stays unused for a ZIP, so switching back to PDF protects the files again.
        val saved = draft(format = ExportFormat.ZIP).copy(hasPassword = true)
        assertTrue(ProfileEditorViewModel.passwordChangeOf(saved, ExportFormat.ZIP) == PasswordChange.Keep)
        assertTrue(ProfileEditorViewModel.passwordChangeOf(saved.copy(clearPassword = true), ExportFormat.ZIP) == PasswordChange.Clear)
        // A password is taken only where its field is shown and checked: a PDF.
        assertTrue(ProfileEditorViewModel.passwordChangeOf(draft(password = "s3cret"), ExportFormat.PDF) == PasswordChange.Set("s3cret"))
        assertTrue(
            ProfileEditorViewModel.passwordChangeOf(draft(format = ExportFormat.ZIP, password = "s3cret"), ExportFormat.ZIP) ==
                PasswordChange.Keep,
        )
        // Remove on a profile with nothing saved changes nothing.
        assertTrue(ProfileEditorViewModel.passwordChangeOf(draft().copy(clearPassword = true), ExportFormat.PDF) == PasswordChange.Keep)
    }

    @Test
    fun `a complete profile on an offered destination has no problems`() {
        assertTrue(ProfileEditorViewModel.problemsOf(draft(), listOf(folder)).isEmpty())
    }

    @Test
    fun `a blank name is a problem`() {
        assertTrue(ProfileProblem.NAME in ProfileEditorViewModel.problemsOf(draft(name = "   "), listOf(folder)))
    }

    @Test
    fun `a destination that is not chosen, or no longer offered, is a problem`() {
        assertTrue(ProfileProblem.DESTINATION in ProfileEditorViewModel.problemsOf(draft(destination = null), listOf(folder)))
        assertTrue(ProfileProblem.DESTINATION in ProfileEditorViewModel.problemsOf(draft(destination = "drive"), listOf(folder)))
    }

    @Test
    fun `a subfolder of plain names is fine, and the root is fine`() {
        assertTrue(ProfileEditorViewModel.subfolderIsSafe(""))
        assertTrue(ProfileEditorViewModel.subfolderIsSafe("Invoices/2026"))
        assertTrue(ProfileEditorViewModel.subfolderIsSafe(" Invoices / 2026 "))
    }

    @Test
    fun `a subfolder with a dot segment or a character a folder name cannot carry is a problem`() {
        assertFalse(ProfileEditorViewModel.subfolderIsSafe("../escape"))
        assertFalse(ProfileEditorViewModel.subfolderIsSafe("Invoices/."))
        assertFalse(ProfileEditorViewModel.subfolderIsSafe("a:b"))
        assertFalse(ProfileEditorViewModel.subfolderIsSafe("a*b"))
        assertFalse(ProfileEditorViewModel.subfolderIsSafe("a|b"))
    }

    @Test
    fun `a naming template with an unclosed brace is a problem, and a closed one is not`() {
        assertFalse(ProfileEditorViewModel.templateIsClosed("{title"))
        assertFalse(ProfileEditorViewModel.templateIsClosed("{title}}"))
        assertTrue(ProfileEditorViewModel.templateIsClosed("{title} {date:yyyy-MM}"))
        assertTrue(ProfileEditorViewModel.templateIsClosed(""))
    }

    @Test
    fun `a password is checked only for a PDF, where it is used`() {
        val tooLong = "x".repeat(200)
        assertTrue(ProfileProblem.PASSWORD in ProfileEditorViewModel.problemsOf(draft(password = tooLong), listOf(folder)))
        assertFalse(
            ProfileProblem.PASSWORD in
                ProfileEditorViewModel.problemsOf(draft(format = ExportFormat.ZIP, password = tooLong), listOf(folder)),
        )
    }
}
