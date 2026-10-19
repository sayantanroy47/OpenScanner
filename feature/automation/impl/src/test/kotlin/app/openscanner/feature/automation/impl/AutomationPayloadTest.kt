// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutomationPayloadTest {
    private val ocr = AutomationOutcome(
        command = "OCR_DONE",
        requestId = null,
        ok = true,
        documentId = "doc-1",
        title = "Invoice",
        pageCount = 2,
        text = "hello world",
    )

    @Test
    fun the_text_is_left_out_unless_the_person_allowed_it() {
        val extras = AutomationPayload.extras(ocr, includeText = false)
        assertThat(extras).doesNotContainKey("text")
        assertThat(extras).doesNotContainKey("text_truncated")
        assertThat(extras["title"]).isEqualTo("Invoice")
        assertThat(extras["page_count"]).isEqualTo(2)
    }

    @Test
    fun the_text_is_included_when_allowed() {
        val extras = AutomationPayload.extras(ocr, includeText = true)
        assertThat(extras["text"]).isEqualTo("hello world")
        assertThat(extras["text_truncated"]).isEqualTo(false)
    }

    @Test
    fun a_text_longer_than_the_limit_is_cut_and_flagged() {
        val long = "a".repeat(AutomationPayload.MAX_TEXT_CHARS + 500)
        val extras = AutomationPayload.extras(ocr.copy(text = long), includeText = true)
        assertThat((extras["text"] as String).length).isEqualTo(AutomationPayload.MAX_TEXT_CHARS)
        assertThat(extras["text_truncated"]).isEqualTo(true)
    }

    @Test
    fun a_text_at_exactly_the_limit_is_not_flagged() {
        val exact = "b".repeat(AutomationPayload.MAX_TEXT_CHARS)
        val extras = AutomationPayload.extras(ocr.copy(text = exact), includeText = true)
        assertThat(extras["text"] as String).isEqualTo(exact)
        assertThat(extras["text_truncated"]).isEqualTo(false)
    }

    @Test
    fun a_failed_reply_carries_its_error_and_no_success_fields() {
        val failed = AutomationOutcome(command = "EXPORT", requestId = "r-1", ok = false, error = "locked")
        val extras = AutomationPayload.extras(failed, includeText = false)
        assertThat(extras["ok"]).isEqualTo(false)
        assertThat(extras["error"]).isEqualTo("locked")
        assertThat(extras["request_id"]).isEqualTo("r-1")
        assertThat(extras).doesNotContainKey("uri")
        assertThat(extras).doesNotContainKey("title")
    }

    @Test
    fun the_upload_and_export_fields_are_named_as_documented() {
        val reply = AutomationOutcome(
            command = "EXPORT",
            requestId = null,
            ok = true,
            uri = "content://app.openscanner/x",
            mime = "application/pdf",
            fileName = "Invoice.pdf",
            jobId = 7L,
            started = true,
        )
        val extras = AutomationPayload.extras(reply, includeText = false)
        assertThat(extras["uri"]).isEqualTo("content://app.openscanner/x")
        assertThat(extras["mime"]).isEqualTo("application/pdf")
        assertThat(extras["file_name"]).isEqualTo("Invoice.pdf")
        assertThat(extras["job_id"]).isEqualTo(7L)
        assertThat(extras["started"]).isEqualTo(true)
    }

    @Test
    fun query_results_are_a_json_array_and_a_snippet_is_present_only_when_given() {
        val hits = listOf(
            QueryHit("d1", "Tax 2025", snippet = "[tax] return"),
            QueryHit("d2", "Gas bill", snippet = null),
        )
        val json = AutomationPayload.queryResults(hits).toString()
        assertThat(json).startsWith("[")
        assertThat(json).contains("\"document_id\":\"d1\"")
        assertThat(json).contains("\"snippet\":\"[tax] return\"")
        assertThat(json).contains("\"document_id\":\"d2\"")
        assertThat(json.split("\"snippet\"").size - 1).isEqualTo(1)
    }
}
