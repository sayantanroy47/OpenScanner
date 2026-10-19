// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_COMMAND
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_CREATED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_COUNT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_DOCUMENT_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_ERROR
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_FILE_NAME
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_JOB_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_MIME
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_OK
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_PAGE_COUNT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_REQUEST_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_RESULTS
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_STARTED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TEXT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TEXT_TRUNCATED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TITLE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What one command, or one event, came to (M7 7.5). It becomes the extras of a RESULT, SCAN_FINISHED or OCR_DONE broadcast.
 *
 * Every field is optional: a reply carries only what applies to its command, and a field that is null is left out of the broadcast
 * rather than sent empty.
 */
data class AutomationOutcome(
    /** The command, or the event, this is about: `SCAN`, `EXPORT`, `UPLOAD`, `QUERY`, `SCAN_FINISHED` or `OCR_DONE`. */
    val command: String,
    val requestId: String?,
    val ok: Boolean,
    /** A short code for what went wrong, present when [ok] is false (`locked`, `not_found`, `failed`, `invalid_document_id`...). */
    val error: String? = null,
    val documentId: String? = null,
    val title: String? = null,
    val pageCount: Int? = null,
    val created: Boolean? = null,
    /** The content URI of an exported file, when it was saved or granted. */
    val uri: String? = null,
    val mime: String? = null,
    val fileName: String? = null,
    val jobId: Long? = null,
    /** For an upload: true when a new send was started, false when the same content was already queued or sent. */
    val started: Boolean? = null,
    val count: Int? = null,
    /** A JSON array of search hits, as text. */
    val results: String? = null,
    /** The recognised text. Set only when the person allowed text; [AutomationPayload.extras] drops it otherwise. */
    val text: String? = null,
)

/** A search hit as an automation sees it. The snippet is null unless the person allowed recognised text. */
data class QueryHit(
    val documentId: String,
    val title: String,
    val snippet: String?,
)

/** The extras of every reply and event, and the JSON of search results (M7 7.5, decision D10). */
object AutomationPayload {
    /** The most text an event or a reply carries; a longer text is cut here and flagged with `text_truncated`. */
    const val MAX_TEXT_CHARS = 10_000

    /**
     * The extras [outcome] is sent with.
     *
     * The text is included only when [includeText] is on, and it is cut at [MAX_TEXT_CHARS]; the cut is recorded in
     * `text_truncated` so the automation knows it did not get the whole page.
     */
    fun extras(outcome: AutomationOutcome, includeText: Boolean): Map<String, Any> {
        val extras = LinkedHashMap<String, Any>()
        extras[EXTRA_COMMAND] = outcome.command
        outcome.requestId?.let { extras[EXTRA_REQUEST_ID] = it }
        extras[EXTRA_OK] = outcome.ok
        outcome.error?.let { extras[EXTRA_ERROR] = it }
        outcome.documentId?.let { extras[EXTRA_DOCUMENT_ID] = it }
        outcome.title?.let { extras[EXTRA_TITLE] = it }
        outcome.pageCount?.let { extras[EXTRA_PAGE_COUNT] = it }
        outcome.created?.let { extras[EXTRA_CREATED] = it }
        outcome.uri?.let { extras[EXTRA_URI] = it }
        outcome.mime?.let { extras[EXTRA_MIME] = it }
        outcome.fileName?.let { extras[EXTRA_FILE_NAME] = it }
        outcome.jobId?.let { extras[EXTRA_JOB_ID] = it }
        outcome.started?.let { extras[EXTRA_STARTED] = it }
        outcome.count?.let { extras[EXTRA_COUNT] = it }
        outcome.results?.let { extras[EXTRA_RESULTS] = it }
        if (includeText) {
            outcome.text?.let { text ->
                val truncated = text.length > MAX_TEXT_CHARS
                extras[EXTRA_TEXT] = if (truncated) text.take(MAX_TEXT_CHARS) else text
                extras[EXTRA_TEXT_TRUNCATED] = truncated
            }
        }
        return extras
    }

    /** The search hits as a JSON array of `{document_id, title, snippet}`; `snippet` is left out where it is null. */
    fun queryResults(hits: List<QueryHit>): JsonArray = buildJsonArray {
        hits.forEach { hit ->
            add(
                buildJsonObject {
                    put("document_id", hit.documentId)
                    put("title", hit.title)
                    hit.snippet?.let { put("snippet", it) }
                },
            )
        }
    }
}
