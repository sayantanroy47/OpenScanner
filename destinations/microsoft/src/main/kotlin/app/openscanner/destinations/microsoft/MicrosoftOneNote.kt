// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.destinations.microsoft.MicrosoftJson.string
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import java.security.SecureRandom
import java.time.Instant

/** A step that either yields its value or stops the attempt with the result to report. */
internal sealed interface Step<out T> {
    class Ok<T>(val value: T) : Step<T>

    class Stop(val result: UploadResult) : Step<Nothing>
}

/**
 * A scanned document as a OneNote page (FR-SND-014): one page per file, in the section the person chose or in the
 * OpenScanner
 * notebook's Scans section.
 *
 * The page is a `multipart/form-data` POST of two parts: `Presentation`, the page's HTML, which names the file and
 * holds an `<object>`
 * pointing at the second part; and `fileBlock`, the file's bytes. Microsoft limits each part to [maxPartBytes], so a
 * larger file is
 * refused as [MicrosoftReasons.ONENOTE_TOO_LARGE] rather than sent.
 *
 * OneNote has no content hash, so a retry after a lost reply is recognised differently: before the POST, the section is
 * searched for a
 * page with the same title created in the last [DUPLICATE_WINDOW_MILLIS]. That is the limitation: a page of the same
 * title made by hand in
 * that window is taken for the upload, and the upload is not sent. The window is short for that reason.
 */
internal class MicrosoftOneNote(
    private val graph: MicrosoftGraph,
    private val choices: MicrosoftChoices,
    private val maxPartBytes: Long = MAX_PART_BYTES,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    suspend fun upload(request: UploadRequest): UploadResult {
        val file = request.file
        if (!file.isFile) return UploadResult.Failed(MicrosoftReasons.FILE_MISSING)
        val total = file.length()
        if (total > maxPartBytes) return UploadResult.Failed(MicrosoftReasons.ONENOTE_TOO_LARGE)

        val section = when (val step = sectionId()) {
            is Step.Ok -> step.value
            is Step.Stop -> return step.result
        }
        when (val step = pageSentRecently(section, request.displayName)) {
            is Step.Ok -> step.value?.let { return UploadResult.Stored(remoteId = it, remoteSize = total) }
            is Step.Stop -> return step.result
        }
        return createPage(request, section, total)
    }

    /**
     * The section pages go to: the one the person chose, else the OpenScanner notebook's Scans section, found or
     * created.
     */
    private suspend fun sectionId(): Step<String> {
        choices.oneNoteSection()?.let { return Step.Ok(it.id) }
        choices.defaultOneNoteSectionId()?.let { return Step.Ok(it) }
        val notebook = when (val step = findOrCreate("${graph.base}/me/onenote/notebooks", NOTEBOOK_NAME)) {
            is Step.Ok -> step.value
            is Step.Stop -> return step
        }
        val section = when (
            val step = findOrCreate(
                "${graph.base}/me/onenote/notebooks/${UrlCodec.encode(notebook)}/sections",
                SECTION_NAME,
            )
        ) {
            is Step.Ok -> step.value
            is Step.Stop -> return step
        }
        choices.rememberDefaultOneNoteSection(section)
        return Step.Ok(section)
    }

    /** The id of the item in [collection] named [name]: the first match, or a new item when there is none. */
    private suspend fun findOrCreate(collection: String, name: String): Step<String> {
        val listing = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(
                method = "GET",
                url = UrlCodec.url(collection, listOf("\$select" to "id,displayName")),
                headers = graph.authorized(token),
            )
        }
        when (listing) {
            is GraphExchange.Stop -> return Step.Stop(listing.result)
            is GraphExchange.Lost -> return Step.Stop(UploadResult.Retry(MicrosoftReasons.NETWORK))
            is GraphExchange.Reply -> {
                if (!listing.reply.isSuccess) return Step.Stop(graph.failureFor(listing.reply))
                MicrosoftJson.collectionOf(listing.reply)
                    .firstOrNull { it.string("displayName") == name }
                    ?.string("id")
                    ?.let { return Step.Ok(it) }
            }
        }

        val body = "{\"displayName\":${MicrosoftJson.quote(name)}}".toByteArray(Charsets.UTF_8)
        val created = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(
                method = "POST",
                url = collection,
                headers = graph.authorized(token),
                body = HttpBody.bytes(JSON_TYPE, body),
            )
        }
        return when (created) {
            is GraphExchange.Stop -> Step.Stop(created.result)
            is GraphExchange.Lost -> Step.Stop(UploadResult.Retry(MicrosoftReasons.NETWORK))
            is GraphExchange.Reply -> when {
                !created.reply.isSuccess -> Step.Stop(graph.failureFor(created.reply))
                else -> {
                    val id = MicrosoftJson.objectOf(created.reply).string("id")
                    if (id == null) Step.Stop(UploadResult.Retry(MicrosoftReasons.BAD_REPLY)) else Step.Ok(id)
                }
            }
        }
    }

    /**
     * The id of a page with [title] that [section] received in the last [DUPLICATE_WINDOW_MILLIS], or null when there
     * is none.
     */
    private suspend fun pageSentRecently(section: String, title: String): Step<String?> {
        val url = UrlCodec.url(
            "${graph.base}/me/onenote/sections/${UrlCodec.encode(section)}/pages",
            listOf("\$filter" to "title eq ${odataString(title)}", "\$select" to "id,title,createdDateTime"),
        )
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(method = "GET", url = url, headers = graph.authorized(token))
        }
        return when (exchange) {
            is GraphExchange.Stop -> Step.Stop(exchange.result)
            is GraphExchange.Lost -> Step.Stop(UploadResult.Retry(MicrosoftReasons.NETWORK))
            is GraphExchange.Reply -> if (!exchange.reply.isSuccess) {
                Step.Stop(graph.failureFor(exchange.reply))
            } else {
                val earliest = now() - DUPLICATE_WINDOW_MILLIS
                val match = MicrosoftJson.collectionOf(exchange.reply).firstOrNull { page ->
                    page.string("title") == title && createdAfter(page.string("createdDateTime"), earliest)
                }
                Step.Ok(match?.string("id"))
            }
        }
    }

    private suspend fun createPage(request: UploadRequest, section: String, total: Long): UploadResult {
        val boundary = "os_onenote_" + PkceChallenge.randomToken(random, BOUNDARY_BYTES)
        val head = (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"Presentation\"\r\n" +
                "Content-Type: text/html\r\n\r\n" +
                presentation(request.displayName, request.mimeType) +
                "\r\n--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"fileBlock\"\r\n" +
                "Content-Type: ${request.mimeType}\r\n\r\n"
            ).toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val media = HttpBody.fileRange(request.mimeType, request.file, 0, total)
        val body = HttpBody("multipart/form-data; boundary=$boundary", head.size + total + tail.size) { out ->
            out.write(head)
            media.write(out)
            out.write(tail)
        }
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(
                method = "POST",
                url = "${graph.base}/me/onenote/sections/${UrlCodec.encode(section)}/pages",
                headers = graph.authorized(token),
                body = body,
            )
        }
        return when (exchange) {
            // The page may have been made and only the reply lost; the duplicate check on the next attempt finds it.
            is GraphExchange.Lost -> UploadResult.Retry(MicrosoftReasons.NETWORK)
            is GraphExchange.Stop -> exchange.result
            is GraphExchange.Reply -> when {
                exchange.reply.isSuccess -> {
                    val id = MicrosoftJson.objectOf(exchange.reply).string("id")
                    if (id == null) UploadResult.Retry(MicrosoftReasons.BAD_REPLY) else UploadResult.Stored(id, total)
                }

                exchange.reply.code == HTTP_NOT_FOUND -> {
                    // The section is gone: forget the remembered default, so the next attempt finds or creates it
                    // again.
                    choices.rememberDefaultOneNoteSection(null)
                    UploadResult.Retry(MicrosoftReasons.LOCATION_GONE)
                }

                exchange.reply.code == HTTP_PAYLOAD_TOO_LARGE -> UploadResult.Failed(MicrosoftReasons.ONENOTE_TOO_LARGE)
                else -> graph.failureFor(exchange.reply)
            }
        }
    }

    private fun createdAfter(created: String?, earliest: Long): Boolean {
        if (created == null) return false
        val millis = runCatching { Instant.parse(created).toEpochMilli() }.getOrNull() ?: return false
        return millis >= earliest
    }

    companion object {
        /** OneNote's limit for one part of a request, 25 MB (FR-SND-014). */
        const val MAX_PART_BYTES = 25L * 1024 * 1024

        /**
         * How far back a page with the same title counts as this upload sent earlier (see the class's note on the
         * limitation).
         */
        const val DUPLICATE_WINDOW_MILLIS = 24L * 60 * 60 * 1000

        const val NOTEBOOK_NAME = "OpenScanner"
        const val SECTION_NAME = "Scans"

        private const val JSON_TYPE = "application/json; charset=UTF-8"
        private const val BOUNDARY_BYTES = 18
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_PAYLOAD_TOO_LARGE = 413

        /** The page's HTML: the file's name as its title and first line, and an `<object>` for the file part. */
        internal fun presentation(displayName: String, mimeType: String): String {
            val name = escapeHtml(displayName)
            return "<!DOCTYPE html>\n<html>\n<head>\n<title>$name</title>\n</head>\n<body>\n" +
                "<p>$name</p>\n" +
                "<object data-attachment=\"$name\" data=\"name:fileBlock\" type=\"${escapeHtml(mimeType)}\"/>\n" +
                "</body>\n</html>"
        }

        /** A string as an OData literal: quoted, with each quote doubled. */
        internal fun odataString(value: String): String = "'" + value.replace("'", "''") + "'"

        private fun escapeHtml(value: String): String = buildString {
            for (char in value) {
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(char)
                }
            }
        }
    }
}
