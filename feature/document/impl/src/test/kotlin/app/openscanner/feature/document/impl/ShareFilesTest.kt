// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import app.openscanner.core.domain.proactive.DueKind
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.document.impl.proactive.ProactiveIntents
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/**
 * The share intents for a vCard and a calendar file (FR-SND-017): the type, the one stream, the read grant, and the file names a
 * person can read. The calendar file a due date is shared as is checked against the same writer the share uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ShareFilesTest {
    private val uri: Uri = "content://app.openscanner.test.fileprovider/export/Priya%20Raman.vcf".toUri()

    @Test
    fun `a vCard is sent as one stream of its type, with a read grant for that file only`() {
        val intent = ShareFiles.sendIntent(uri, "text/vcard", "Priya Raman.vcf")

        assertThat(intent.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(intent.type).isEqualTo("text/vcard")
        assertThat(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(intent.clipData?.getItemAt(0)?.uri).isEqualTo(uri)
    }

    @Test
    fun `a calendar file is sent with the calendar type`() {
        val intent = ShareFiles.sendIntent(uri, "text/calendar", "Due.ics")

        assertThat(intent.type).isEqualTo("text/calendar")
        assertThat(intent.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo("Due.ics")
    }

    @Test
    fun `a file name keeps letters, digits and a few marks, and turns anything else into an underscore`() {
        assertThat(ShareFiles.fileName("Priya Raman", "vcf")).isEqualTo("Priya Raman.vcf")
        assertThat(ShareFiles.fileName("Acme/Ops: Q3?", "ics")).isEqualTo("Acme_Ops_ Q3_.ics")
    }

    @Test
    fun `a file name with nothing usable is the app's name, and a long one is cut`() {
        assertThat(ShareFiles.fileName("   ", "vcf")).isEqualTo("OpenScanner.vcf")
        assertThat(ShareFiles.fileName("///", "vcf")).isEqualTo("___.vcf")
        assertThat(ShareFiles.fileName("a".repeat(100), "vcf")).isEqualTo("a".repeat(60) + ".vcf")
    }

    @Test
    fun `a due date's calendar file names the document and the date, and reminds the day before`() {
        val due = DueRecord(
            id = 1,
            documentId = DocumentId("doc-7"),
            kind = DueKind.DUE,
            date = LocalDate.of(2026, 11, 3),
            literal = "3 November 2026",
            pageIndex = 0,
            confidence = 0.9f,
            state = DueState.SUGGESTED,
            reminderAt = null,
        )

        val ics = ProactiveIntents.calendarFileText(
            due = due,
            title = "Due: 3 Nov 2026",
            description = "Found in a document scanned with OpenScanner.",
            stamp = Instant.parse("2026-10-19T08:30:05Z"),
        )

        assertThat(ics).contains("UID:doc-7-20261103@openscanner.app\r\n")
        assertThat(ics).contains("DTSTART;VALUE=DATE:20261103\r\n")
        assertThat(ics).contains("SUMMARY:Due: 3 Nov 2026\r\n")
        assertThat(ics).contains("TRIGGER:-P1D\r\n")
    }
}
