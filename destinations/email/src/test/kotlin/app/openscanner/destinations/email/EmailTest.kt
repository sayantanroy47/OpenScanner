// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.email

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDateTime
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
class EmailTest {
    private val document = Document(
        id = DocumentId("doc-1"),
        title = "Invoice March",
        docType = DocumentType.RECEIPT,
        createdAt = Instant.parse("2026-03-14T09:00:00Z"),
        updatedAt = Instant.parse("2026-03-14T09:00:00Z"),
    )

    @Test
    fun `the title and page count are filled into the template`() {
        assertEquals("Invoice March, 3 pages", EmailTemplate.render("{title}, {pages} pages", document, 3))
    }

    @Test
    fun `the date token uses the naming template's date pattern`() {
        // {date} is the moment of sending, not the document's date; the test fixes that moment so the expectation is exact.
        val sentAt = LocalDateTime.of(2026, 3, 14, 9, 0)
        assertEquals("2026-03", EmailTemplate.render("{date:yyyy-MM}", document, 1, sentAt))
    }

    @Test
    fun `an unknown token is left as typed, so a typo shows in the email`() {
        assertEquals("Invoice {titel}", EmailTemplate.render("Invoice {titel}", document, 1))
    }

    @Test
    fun `a blank template renders as the default naming template`() {
        assertEquals("Invoice March", EmailTemplate.render("   ", document, 1))
    }

    @Test
    fun `recipients split on commas and semicolons, and blanks are dropped`() {
        assertEquals(
            listOf("a@example.org", "b@example.org", "c@example.org"),
            EmailTemplate.recipients(" a@example.org, b@example.org;; c@example.org , "),
        )
    }

    @Test
    fun `no recipients means the mail app chooses them`() {
        assertTrue(EmailTemplate.recipients("  ").isEmpty())
    }

    @Test
    fun `one attachment is an ACTION_SEND carrying the stream, subject and text`() {
        val uri = "content://app.openscanner.test.fileprovider/exports/invoice.pdf".toUri()
        val intent = EmailIntent.build(
            recipients = listOf("me@example.org"),
            subject = "Invoice March",
            body = "3 pages",
            attachments = listOf(uri),
            mimeType = "application/pdf",
            displayName = "Invoice March.pdf",
        )
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/pdf", intent.type)
        assertEquals(uri, intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals(listOf("me@example.org"), intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList())
        assertEquals("Invoice March", intent.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals("3 pages", intent.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `several attachments are an ACTION_SEND_MULTIPLE with every URI`() {
        val uris = listOf(
            "content://app.openscanner.test.fileprovider/p/1.jpg".toUri(),
            "content://app.openscanner.test.fileprovider/p/2.jpg".toUri(),
        )
        val intent = EmailIntent.build(emptyList(), "", "", uris, "image/jpeg", "Pages")
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        val streams = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals(uris, streams)
        assertEquals(2, intent.clipData?.itemCount)
    }

    @Test
    fun `no recipient, subject or text leaves those extras out rather than sending empty ones`() {
        val intent = EmailIntent.build(
            recipients = emptyList(),
            subject = " ",
            body = "",
            attachments = listOf("content://x/y.pdf".toUri()),
            mimeType = "application/pdf",
            displayName = "y.pdf",
        )
        assertFalse(intent.hasExtra(Intent.EXTRA_EMAIL))
        assertFalse(intent.hasExtra(Intent.EXTRA_SUBJECT))
        assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
        assertNull(intent.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an email with nothing attached is refused`() {
        EmailIntent.build(emptyList(), "subject", "body", emptyList(), "application/pdf", "x.pdf")
    }

    @Test
    fun `the default subject and body resolve to the app's strings`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals("{title}", context.getString(R.string.os_destinations_email_default_subject))
        assertEquals("{title}, {pages} pages, {date}", context.getString(R.string.os_destinations_email_default_body))
    }
}
