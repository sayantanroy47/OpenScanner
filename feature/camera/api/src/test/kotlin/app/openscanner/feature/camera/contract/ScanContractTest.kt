// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The caller's side of the scan intent (M1 1.13-06). */
@RunWith(RobolectricTestRunner::class)
class ScanContractTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val contract = ScanContract()

    @Test
    fun the_request_becomes_an_explicit_intent_with_its_extras() {
        val intent = contract.createIntent(
            context,
            ScanRequest(mode = "receipt", format = ScanFormat.IMAGE, maxBytes = 500_000L, keepCopy = true),
        )

        assertThat(intent.action).isEqualTo(ScanIntents.ACTION_SCAN)
        assertThat(intent.`package`).isEqualTo(ScanIntents.PACKAGE)
        assertThat(intent.getStringExtra(ScanIntents.EXTRA_MODE)).isEqualTo("receipt")
        assertThat(intent.getStringExtra(ScanIntents.EXTRA_FORMAT)).isEqualTo("image")
        assertThat(intent.getLongExtra(ScanIntents.EXTRA_MAX_BYTES, 0)).isEqualTo(500_000L)
        assertThat(intent.getBooleanExtra(ScanIntents.EXTRA_KEEP_COPY, false)).isTrue()
    }

    @Test
    fun an_output_uri_is_sent_with_a_write_grant() {
        val output = "content://caller.example/scans/1".toUri()

        val intent = contract.createIntent(context, ScanRequest(output = output))

        assertThat(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isNotEqualTo(0)
        assertThat(intent.clipData?.getItemAt(0)?.uri).isEqualTo(output)
    }

    @Test
    fun a_plain_request_asks_for_a_pdf_and_keeps_nothing() {
        val intent = contract.createIntent(context, ScanRequest())

        assertThat(intent.getStringExtra(ScanIntents.EXTRA_FORMAT)).isEqualTo("pdf")
        assertThat(intent.getBooleanExtra(ScanIntents.EXTRA_KEEP_COPY, true)).isFalse()
        assertThat(intent.hasExtra(ScanIntents.EXTRA_MAX_BYTES)).isFalse()
    }

    @Test
    fun a_result_is_read_back_into_the_types_the_caller_uses() {
        val uri = "content://app.openscanner.fileprovider/exports/x.pdf".toUri()
        val data = Intent().setDataAndType(uri, "application/pdf")
            .putExtra(ScanIntents.EXTRA_PAGES, 3)
            .putExtra(ScanIntents.EXTRA_SIZE_BYTES, 120_000L)
            .putExtra(ScanIntents.EXTRA_DOCUMENT, "doc-1")

        val result = contract.parseResult(Activity.RESULT_OK, data)

        assertThat(result).isEqualTo(ScanResult.Success(uri, "application/pdf", 3, 120_000L, "doc-1"))
    }

    @Test
    fun a_cancel_and_a_result_with_nothing_in_it_are_told_apart() {
        assertThat(contract.parseResult(Activity.RESULT_CANCELED, null)).isEqualTo(ScanResult.Cancelled)
        assertThat(contract.parseResult(Activity.RESULT_OK, Intent())).isEqualTo(ScanResult.Failed("no_result"))
        val withError = Intent().putExtra(ScanIntents.EXTRA_ERROR, "export_failed")
        val failed = contract.parseResult(Activity.RESULT_OK, withError)
        assertThat(failed).isEqualTo(ScanResult.Failed("export_failed"))
    }

    @Test
    fun an_unknown_format_means_a_pdf() {
        assertThat(ScanFormat.fromId("image")).isEqualTo(ScanFormat.IMAGE)
        assertThat(ScanFormat.fromId("docx")).isEqualTo(ScanFormat.PDF)
        assertThat(ScanFormat.fromId(null)).isEqualTo(ScanFormat.PDF)
    }
}
