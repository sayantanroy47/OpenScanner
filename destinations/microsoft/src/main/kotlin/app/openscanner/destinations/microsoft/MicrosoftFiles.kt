// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.destinations.microsoft.MicrosoftJson.long
import app.openscanner.destinations.microsoft.MicrosoftJson.string
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.URI
import kotlin.random.Random

/**
 * Where a file goes: a drive's root, and the folder under it.
 *
 * @param drivePath the drive's Graph path: `/me/drive/special/approot` for the app's own folder (OneDrive),
 * `/drives/<id>/root` for a
 *   SharePoint library.
 * @param rootFolder the folder the module keeps its files in under the drive, `OpenScanner` for a library, or null for
 * the app folder,
 *   which is already the app's own.
 */
internal class MicrosoftLocation(val drivePath: String, val rootFolder: String?)

/**
 * Uploads one file to OneDrive or a SharePoint library through Graph (FR-SND-009, NFR-REL-003).
 *
 * One [upload] is one attempt from the queue:
 * 1. a resumable session left by an earlier attempt is asked where it got to, and continued (a session Microsoft no
 * longer knows is
 *    started again in the same attempt);
 * 2. the item at the path is looked up: a file there with the same size and the same `quickXorHash` is reported as
 * stored, so a reply
 *    lost after Microsoft wrote the file never becomes a second copy;
 * 3. otherwise the request's [ConflictPolicy] decides: [ConflictPolicy.KEEP_BOTH] renames the new file,
 * [ConflictPolicy.REPLACE]
 *    replaces, [ConflictPolicy.SKIP] reports the existing file and writes nothing;
 * 4. a file up to [smallMaxBytes] goes up in one PUT; a larger one through an upload session, in [chunkBytes] chunks,
 * each confirmed by
 *    Microsoft's `nextExpectedRanges` before the next.
 *
 * Every request goes through [MicrosoftGraph], so it is in the egress ledger as [EgressPurpose.DESTINATION_UPLOAD].
 */
internal class MicrosoftFiles(
    private val graph: MicrosoftGraph,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    private val smallMaxBytes: Long = SMALL_MAX_BYTES,
    private val maxTransferFailures: Int = MAX_TRANSFER_FAILURES,
    /**
     * Address prefixes an upload session may live at, besides Microsoft's own hosts. Tests name their loopback server
     * here.
     */
    private val trustedSessionPrefixes: List<String> = emptyList(),
) {
    init {
        require(chunkBytes > 0 && chunkBytes % CHUNK_GRANULE == 0) { "Microsoft takes chunks in multiples of 320 KiB" }
    }

    suspend fun upload(original: UploadRequest, location: MicrosoftLocation): UploadResult {
        // OneDrive and SharePoint refuse some characters in a name (a colon, say): the file is written under the storable form of it.
        val request = original.copy(displayName = storableName(original.displayName))
        val file = request.file
        if (!file.isFile) return UploadResult.Failed(MicrosoftReasons.FILE_MISSING)
        val total = file.length()

        // A session made for other bytes (a file re-exported after an earlier attempt, say) is not continued: its offset would splice two
        // different files together. The token names the content hash it was made for, so only the same file resumes.
        sessionOf(request.resumeToken, request.contentHash)?.takeIf(::isTrustedSession)?.takeIf { total > smallMaxBytes }?.let { session ->
            when (val status = status(session)) {
                is Status.Done -> return status.result

                is Status.At -> return transfer(session, request, total, status.offset).withSession(request.contentHash)

                is Status.Stop -> return status.result

                Status.Lost -> return UploadResult.Retry(MicrosoftReasons.NETWORK)

                // Microsoft forgot the session. Start again; the existence check below still applies.
                Status.Expired -> Unit
            }
        }

        val target = when (val chosen = chooseTarget(request, location, total)) {
            is Target.Done -> return chosen.result
            is Target.Write -> chosen
        }
        return if (total <= smallMaxBytes) {
            simple(request, location, total, target.name, target.behavior)
        } else {
            session(request, location, total, target.name, target.behavior)
        }
    }

    /**
     * Where the file is written, or the result to report instead. Under [ConflictPolicy.KEEP_BOTH] the app picks the name itself:
     * the first of "Name.ext", "Name (2).ext", ... that holds no file, or that holds a file with the same content (a retry of a
     * send whose reply was lost). Graph's own "rename" would name the copy in a way this app cannot find again, so a second copy
     * would be written on the retry; the name chosen here is written with "fail", so a file that appears in between is a conflict
     * for the next attempt rather than a silent copy.
     */
    private suspend fun chooseTarget(request: UploadRequest, location: MicrosoftLocation, total: Long): Target {
        if (request.conflict == ConflictPolicy.KEEP_BOTH) {
            for (copy in 0..MAX_COPIES) {
                val name = if (copy == 0) request.displayName else numberedName(request.displayName, copy)
                val existing = when (val found = existingItem(request, location, name)) {
                    is Found.Item -> found.item
                    is Found.Stop -> return Target.Done(found.result)
                    Found.Absent -> return Target.Write(name, behavior = "fail")
                }
                val id = existing.string("id")
                if (id != null && sameContent(existing, request.file, total)) {
                    return Target.Done(UploadResult.Stored(remoteId = id, remoteSize = total))
                }
            }
            return Target.Done(UploadResult.Failed(MicrosoftReasons.REFUSED))
        }
        val existing = when (val found = existingItem(request, location, request.displayName)) {
            is Found.Item -> found.item
            is Found.Stop -> return Target.Done(found.result)
            Found.Absent -> null
        }
        if (existing == null) {
            // Nothing is there now: Skip writes only if it is still absent when Microsoft applies the write (a file that appeared
            // since the check is a conflict, and the next attempt reports it). Replace writes the new file.
            val behavior = if (request.conflict == ConflictPolicy.SKIP) "fail" else "replace"
            return Target.Write(request.displayName, behavior)
        }
        val id = existing.string("id")
        if (id != null && sameContent(existing, request.file, total)) {
            return Target.Done(UploadResult.Stored(remoteId = id, remoteSize = total))
        }
        if (id != null && request.conflict == ConflictPolicy.SKIP) {
            return Target.Done(UploadResult.Stored(remoteId = id, remoteSize = existing.long("size")))
        }
        return Target.Write(request.displayName, behavior = "replace")
    }

    /** The same size and the same quickXorHash: the item is this file. */
    private fun sameContent(item: JsonObject, file: File, total: Long): Boolean =
        item.long("size") == total && MicrosoftJson.quickXorHashOf(item) == QuickXorHash.of(file)

    /** "Scan.pdf" as "Scan (2).pdf" for copy 2; a name with no extension gets the number at its end. */
    private fun numberedName(name: String, copy: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($copy)${name.substring(dot)}" else "$name ($copy)"
    }

    // ------------------------------------------------------------------------------------------------------------
    // The item at the path, and the write in one request
    // ------------------------------------------------------------------------------------------------------------

    /**
     * The item the request's name resolves to, if any. A 404 means there is none; any other failure stops the attempt.
     */
    private suspend fun existingItem(request: UploadRequest, location: MicrosoftLocation, name: String): Found {
        val url = UrlCodec.url(
            itemUrl(location, request.subfolder, name),
            listOf("\$select" to "id,name,size,file"),
        )
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(method = "GET", url = url, headers = graph.authorized(token))
        }
        return when (exchange) {
            is GraphExchange.Stop -> Found.Stop(exchange.result)

            is GraphExchange.Lost -> Found.Stop(UploadResult.Retry(MicrosoftReasons.NETWORK))

            is GraphExchange.Reply -> when {
                exchange.reply.isSuccess -> Found.Item(MicrosoftJson.objectOf(exchange.reply))
                exchange.reply.code == HTTP_NOT_FOUND -> Found.Absent
                else -> Found.Stop(graph.failureFor(exchange.reply))
            }
        }
    }

    private suspend fun simple(
        request: UploadRequest,
        location: MicrosoftLocation,
        total: Long,
        name: String,
        behavior: String,
    ): UploadResult {
        val url = UrlCodec.url(
            itemUrl(location, request.subfolder, name) + "/content",
            listOf("@microsoft.graph.conflictBehavior" to behavior),
        )
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(
                method = "PUT",
                url = url,
                headers = graph.authorized(token),
                body = HttpBody.fileRange(request.mimeType, request.file, 0, total),
            )
        }
        return when (exchange) {
            is GraphExchange.Stop -> exchange.result

            // The file may have been written and only the reply lost; the next attempt's check finds it.
            is GraphExchange.Lost -> UploadResult.Retry(MicrosoftReasons.NETWORK)

            is GraphExchange.Reply -> when {
                exchange.reply.isSuccess -> stored(exchange.reply, total)
                exchange.reply.code == HTTP_NOT_FOUND -> UploadResult.Failed(MicrosoftReasons.LOCATION_GONE)
                exchange.reply.code == HTTP_CONFLICT -> UploadResult.Retry(MicrosoftReasons.NAME_TAKEN)
                else -> graph.failureFor(exchange.reply)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Upload sessions: a session, then chunks, each acknowledged with the bytes Microsoft holds
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun session(
        request: UploadRequest,
        location: MicrosoftLocation,
        total: Long,
        name: String,
        behavior: String,
    ): UploadResult {
        val body = "{\"item\":{\"@microsoft.graph.conflictBehavior\":${MicrosoftJson.quote(behavior)}," +
            "\"name\":${MicrosoftJson.quote(name)}}}"
        val url = itemUrl(location, request.subfolder, name) + "/createUploadSession"
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(
                method = "POST",
                url = url,
                headers = graph.authorized(token),
                body = HttpBody.bytes(JSON_TYPE, body.toByteArray(Charsets.UTF_8)),
            )
        }
        val reply = when (exchange) {
            is GraphExchange.Stop -> return exchange.result
            is GraphExchange.Lost -> return UploadResult.Retry(MicrosoftReasons.NETWORK)
            is GraphExchange.Reply -> exchange.reply
        }
        if (!reply.isSuccess) {
            if (reply.code == HTTP_NOT_FOUND) return UploadResult.Failed(MicrosoftReasons.LOCATION_GONE)
            return graph.failureFor(reply)
        }
        val session = MicrosoftJson.uploadUrlOf(reply) ?: return UploadResult.Retry(MicrosoftReasons.BAD_REPLY)
        // The session address is where the bytes will go, and it needs no bearer token: only Microsoft's own hosts are
        // trusted.
        if (!isTrustedSession(session)) return UploadResult.Failed(MicrosoftReasons.BAD_REPLY)
        return transfer(session, request, total, startOffset = 0).withSession(request.contentHash)
    }

    /**
     * Sends the bytes of [request] from [startOffset] to the end, one chunk per request.
     *
     * Microsoft answers a chunk with 202 and the `nextExpectedRanges` it still needs, which may be less than was sent;
     * the next chunk starts
     * there. A dropped connection or a server error is followed by a status query, and the transfer continues from what
     * Microsoft reports.
     * After [maxTransferFailures] such failures, or a rate limit, the attempt ends with [UploadResult.Partial] so the
     * queue keeps the
     * session and the next attempt resumes rather than starting again. A rate limit's or an outage's `Retry-After` travels with
     * that [UploadResult.Partial], and the queue waits for it before the next attempt.
     */
    private suspend fun transfer(
        session: String,
        request: UploadRequest,
        total: Long,
        startOffset: Long,
    ): UploadResult {
        var offset = startOffset
        var failures = 0
        var askStatus = false
        while (true) {
            if (askStatus) {
                when (val status = status(session)) {
                    is Status.Done -> {
                        return status.result
                    }

                    is Status.At -> {
                        offset = status.offset
                        askStatus = false
                    }

                    Status.Expired -> {
                        return UploadResult.Retry(MicrosoftReasons.SESSION_EXPIRED)
                    }

                    is Status.Stop -> {
                        return stopped(status.result, session, offset)
                    }

                    Status.Lost -> {
                        if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                        backoff(failures)
                        continue
                    }
                }
            }
            if (offset >= total) {
                // Microsoft holds every byte but has not said the file exists: only a status query can tell.
                askStatus = true
                if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                backoff(failures)
                continue
            }

            val length = minOf(chunkBytes.toLong(), total - offset)
            val from = offset
            val exchange = graph.raw(
                EgressPurpose.DESTINATION_UPLOAD,
                HttpCall(
                    method = "PUT",
                    url = session,
                    headers = mapOf("Content-Range" to "bytes $from-${from + length - 1}/$total"),
                    body = HttpBody.fileRange(request.mimeType, request.file, from, length),
                ),
            )
            when (exchange) {
                is GraphExchange.Stop -> {
                    return stopped(exchange.result, session, offset)
                }

                is GraphExchange.Lost -> {
                    askStatus = true
                    if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                    backoff(failures)
                }

                is GraphExchange.Reply -> {
                    val reply = exchange.reply
                    when {
                        // 202 is an intermediate chunk and is also a 2xx: it must be told apart from the final 200/201 before
                        // the success branch, or the first chunk would be read as a finished file with no id.
                        reply.code == HTTP_ACCEPTED -> {
                            offset = MicrosoftJson.nextExpectedOffset(reply) ?: (from + length)
                            request.onProgress(offset)
                        }

                        reply.isSuccess -> {
                            return stored(reply, total)
                        }

                        reply.code == HTTP_NOT_FOUND || reply.code == HTTP_GONE -> {
                            return UploadResult.Retry(MicrosoftReasons.SESSION_EXPIRED)
                        }

                        reply.code >= HTTP_SERVER_ERROR || reply.code == HTTP_RANGE_NOT_SATISFIABLE -> {
                            // An outage that named a wait ends the attempt with it: the next attempt does not start before then.
                            if (reply.code >= HTTP_SERVER_ERROR) {
                                MicrosoftJson.retryAfterMillis(reply)?.let { wait ->
                                    return UploadResult.Partial(session, offset, afterMillis = wait)
                                }
                            }
                            askStatus = true
                            if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                            backoff(failures)
                        }

                        else -> {
                            return stopped(graph.failureFor(reply), session, offset)
                        }
                    }
                }
            }
        }
    }

    /** Asks [session] where it got to. A reply with an `id` means the file is complete and stored. */
    private suspend fun status(session: String): Status {
        val exchange = graph.raw(
            EgressPurpose.DESTINATION_UPLOAD,
            HttpCall(method = "GET", url = session, headers = mapOf("Accept" to "application/json")),
        )
        return when (exchange) {
            is GraphExchange.Stop -> {
                Status.Stop(exchange.result)
            }

            is GraphExchange.Lost -> {
                Status.Lost
            }

            is GraphExchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.code == HTTP_NOT_FOUND || reply.code == HTTP_GONE -> {
                        Status.Expired
                    }

                    reply.isSuccess && MicrosoftJson.objectOf(reply).string("id") != null -> {
                        Status.Done(stored(reply, null))
                    }

                    reply.isSuccess -> {
                        val next = MicrosoftJson.nextExpectedOffset(reply)
                        if (next != null) {
                            Status.At(next)
                        } else {
                            Status.Stop(UploadResult.Retry(MicrosoftReasons.BAD_REPLY))
                        }
                    }

                    reply.code >= HTTP_SERVER_ERROR -> {
                        Status.Lost
                    }

                    else -> {
                        Status.Stop(graph.failureFor(reply))
                    }
                }
            }
        }
    }

    /**
     * A stop in the middle of a transfer keeps the session when trying again later can still finish it. The service's wait travels
     * with it, so the next attempt does not start before the service asked.
     */
    private fun stopped(result: UploadResult, session: String, offset: Long): UploadResult =
        if (result is UploadResult.Retry) UploadResult.Partial(session, offset, afterMillis = result.afterMillis) else result

    private fun stored(reply: HttpReply, total: Long?): UploadResult {
        val item = MicrosoftJson.objectOf(reply)
        val id = item.string("id") ?: return UploadResult.Retry(MicrosoftReasons.BAD_REPLY)
        return UploadResult.Stored(remoteId = id, remoteSize = item.long("size") ?: total)
    }

    /** The session a [resumeToken] names, when the token was made for the file with [contentHash]; null for another file's or an older token. */
    private fun sessionOf(resumeToken: String?, contentHash: String): String? {
        val prefix = contentHash + SESSION_SEPARATOR
        if (resumeToken == null || !resumeToken.startsWith(prefix)) return null
        return resumeToken.removePrefix(prefix)
    }

    /** The result with a session's address made to name the content it belongs to, so a later attempt can check it. */
    private fun UploadResult.withSession(contentHash: String): UploadResult =
        if (this is UploadResult.Partial) copy(resumeToken = contentHash + SESSION_SEPARATOR + resumeToken) else this

    /**
     * Waits before a transfer's next try inside the attempt: 1 s, 2 s, 4 s, capped, plus up to half of that again at random, so a busy
     * service is given a moment and this app's retries do not all arrive together at the same instant.
     */
    private suspend fun backoff(failures: Int) {
        val base = RETRY_BASE_MILLIS shl (failures - 1).coerceIn(0, MAX_BACKOFF_SHIFT)
        delay(minOf(RETRY_CAP_MILLIS, base + Random.nextLong(0L, base / 2 + 1)))
    }

    // ------------------------------------------------------------------------------------------------------------
    // Paths and the rules that map to them
    // ------------------------------------------------------------------------------------------------------------

    /**
     * `<base><drive>:/<segments>:`, the address of an item by its path (`/me/drive/special/approot:/Receipts/a.pdf:`).
     */
    private fun itemUrl(location: MicrosoftLocation, subfolder: String?, name: String): String {
        val folders = subfolder.orEmpty().split('/').map(String::trim).filter(String::isNotEmpty)
        val segments = listOfNotNull(location.rootFolder) + folders + name
        return graph.base + location.drivePath + ":/" + segments.joinToString("/") { UrlCodec.encode(it) } + ":"
    }

    /** A session address Microsoft issued: its own hosts over TLS, or one of [trustedSessionPrefixes]. */
    private fun isTrustedSession(url: String): Boolean {
        if (trustedSessionPrefixes.any { url.startsWith(it) }) return true
        return isMicrosoftSessionUrl(url)
    }

    private sealed interface Target {
        class Write(val name: String, val behavior: String) : Target

        class Done(val result: UploadResult) : Target
    }

    private sealed interface Found {
        class Item(val item: JsonObject) : Found

        class Stop(val result: UploadResult) : Found

        data object Absent : Found
    }

    private sealed interface Status {
        class Done(val result: UploadResult) : Status

        class At(val offset: Long) : Status

        class Stop(val result: UploadResult) : Status

        data object Expired : Status

        data object Lost : Status
    }

    companion object {
        /** Microsoft takes resumable chunks in multiples of this. */
        const val CHUNK_GRANULE = 320 * 1024

        /** Ten granules: 3 MiB and change per request, a few requests for a scan. */
        const val DEFAULT_CHUNK_BYTES = 10 * CHUNK_GRANULE

        /** The largest file sent in one PUT; Graph's simple upload limit. Anything larger uses an upload session. */
        const val SMALL_MAX_BYTES = 4L * 1024 * 1024

        /** Dropped chunks or status queries one attempt survives before handing the session back to the queue. */
        const val MAX_TRANSFER_FAILURES = 3

        /** How many "name (n).ext" copies KEEP_BOTH looks through before it gives up. */
        const val MAX_COPIES = 100

        /** The first wait inside an attempt, doubled after each failure up to [RETRY_CAP_MILLIS]. */
        const val RETRY_BASE_MILLIS = 1_000L
        const val RETRY_CAP_MILLIS = 16_000L
        private const val MAX_BACKOFF_SHIFT = 10

        /** The characters OneDrive and SharePoint refuse in a file name, as Graph's naming rules list them. */
        private const val UNSTORABLE_CHARS = "\"*:<>?/\\|"

        /**
         * [name] with each character OneDrive refuses replaced by `-`, and no trailing dot or space (which it also refuses). A name that
         * is left empty is "Scan". Without this a document titled "Invoice: March" fails every send with a refusal.
         */
        internal fun storableName(name: String): String {
            val cleaned = buildString {
                for (c in name) append(if (c in UNSTORABLE_CHARS || c.isISOControl()) '-' else c)
            }
            return cleaned.trimEnd(' ', '.').ifEmpty { "Scan" }
        }

        /** Separates a resume token's content hash from the session address. A hex hash never contains it. */
        private const val SESSION_SEPARATOR = "|"

        private const val JSON_TYPE = "application/json; charset=UTF-8"
        private const val HTTP_ACCEPTED = 202
        private const val HTTP_CONFLICT = 409
        private const val HTTP_GONE = 410
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val HTTP_SERVER_ERROR = 500

        /**
         * The hosts Microsoft issues upload sessions on, and their subdomains. `1drv.com` is where a personal OneDrive account's session
         * lives (`https://<n>.up.1drv.com/up/...` in Microsoft's own createUploadSession example), so it is trusted with the others.
         */
        private val TRUSTED_HOST_SUFFIXES = listOf("sharepoint.com", "onedrive.com", "live.com", "microsoft.com", "1drv.com")

        /**
         * True when [url] is an https address on one of the hosts Microsoft issues upload sessions on, or a subdomain of one. The host
         * is read as a client reads it (`java.net.URI`), so a `#` or `@` cannot move it: `https://evil.com#.sharepoint.com/up` names
         * `evil.com` and is refused, where a text cut at `/`, `?` and `:` would have read it as a sharepoint host.
         */
        internal fun isMicrosoftSessionUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            // The scheme is null for a relative address, which the receiver of the equals call must not be.
            if (!"https".equals(uri.scheme, ignoreCase = true)) return false
            val host = uri.host?.lowercase() ?: return false
            return TRUSTED_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
        }
    }
}
