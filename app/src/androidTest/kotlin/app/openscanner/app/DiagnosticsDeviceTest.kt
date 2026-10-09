// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.RingLog
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The diagnostics report on a device (M1 1.25-02, FR-SEC-012): it says where it is running and what it holds, and nothing in it
 * is a person's document - not a title, not a path.
 */
@RunWith(AndroidJUnit4::class)
class DiagnosticsDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    @Test
    fun theReportHasEverySectionAndNoDocumentInIt() = runBlocking {
        val secret = "Mortgage statement for Ana Example"
        container.documentRepository.create(title = secret, docType = DocumentType.DOCUMENT, isDraft = false)
        RingLog.add('I', "Test", "opened /data/user/0/app.openscanner/files/docs/x/original.jpg for ana@example.org")

        val report = container.diagnostics.report()
        val text = report.asText()
        println("DIAGNOSTICS\n$text")

        listOf("Device", "Engines and models", "Language packs", "Background work", "Library", "Log").forEach { title ->
            assertTrue("no $title section", report.sections.any { it.title == title })
        }
        assertTrue(text, text.contains("OpenScanner "))
        assertTrue(text, text.contains("pp-ocrv5"))
        assertTrue(text, text.contains("Documents: "))
        assertFalse("a title is in the report", text.contains(secret))
        assertFalse("a path is in the report", text.contains("/data/user"))
        assertFalse("an address is in the report", text.contains("ana@example.org"))
    }
}
