// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.destinations.dropbox.DropboxJson.long
import app.openscanner.destinations.dropbox.DropboxJson.obj
import app.openscanner.destinations.dropbox.DropboxJson.string
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Dropbox's HTTP API, as much of it as an upload needs (FR-SND-009, NFR-REL-003).
 *
 * The app-folder permission means every path is relative to the app's own folder: a file goes to `/<subfolder>/<name>`. One
 * [upload] is one attempt from the queue:
 * 1. the destination path is resolved: a file already there with the same [DropboxContentHash] is reported as stored, so a retry
 *    after a lost reply never makes a second copy; under [ConflictPolicy.KEEP_BOTH] the next free "name (n).ext" is taken;
 * 2. a session left by an earlier attempt is continued from its offset;
 * 3. a file up to [singleMaxBytes] goes up in one request, a larger one through an upload session in [chunkBytes] chunks.
 *
 * Every request goes through [EgressHttp] as [EgressPurpose.DESTINATION_UPLOAD] (the sign-in as `DESTINATION_AUTH`). The access
 * token rides in the `Authorization` header, which neither this class nor the ledger ever writes down.
 */
private fun HttpReply.errorSummary(): String = DropboxJson.errorSummary(this)

internal class DropboxClient(
    private val http: EgressHttp,
    private val tokens: AccessTokenSource,
    private val rpcBase: String = DropboxSettings.RPC_BASE,
    private val contentBase: String = DropboxSettings.CONTENT_BASE,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
    private val singleMaxBytes: Long = SINGLE_MAX_BYTES,
    private val maxTransferFailures: Int = MAX_TRANSFER_FAILURES,
) {
    init {
        require(chunkBytes > 0) { "A chunk has at least one byte" }
    }

    suspend fun upload(request: UploadRequest): UploadResult {
        val file = request.file
        if (!file.isFile) return UploadResult.Failed(DropboxReasons.FILE_MISSING)
        val total = file.length()

        val target = when (val chosen = chooseTarget(request, file)) {
            is Target.Done -> return chosen.result
            is Target.Write -> chosen
        }
        val commit = Commit(target.path, overwrite = target.overwrite)

        // A session made for other bytes (a file re-exported after an earlier attempt, say) is not continued: its offset would join two
        // different files. The token names the content hash it was made for, so only the same file resumes.
        val resume = sessionTokenOf(request.resumeToken)?.takeIf { it.contentHash == request.contentHash }
        if (resume != null && resume.offset <= total) {
            // A session Dropbox has forgotten falls through to a fresh start below; anything else is the attempt's answer.
            val result = transfer(resume.session, resume.offset, request, commit, total)
            if (!isSessionLost(result)) return result
        }
        return if (total <= singleMaxBytes) single(request, commit, total) else session(request, commit, total)
    }

    /** The display name of the signed-in account, or null when Dropbox does not say. Read once after the sign-in. */
    suspend fun accountName(): String? {
        val exchange = send(EgressPurpose.DESTINATION_AUTH) { token ->
            HttpCall(
                method = "POST",
                url = "$rpcBase/users/get_current_account",
                headers = authorized(token),
                // An endpoint without arguments takes the JSON literal `null`.
                body = HttpBody.bytes(JSON_TYPE, NULL_BODY.toByteArray()),
            )
        }
        val reply = (exchange as? Exchange.Reply)?.reply ?: return null
        if (!reply.isSuccess) return null
        val json = DropboxJson.objectOf(reply)
        return json.obj("name")?.string("display_name") ?: json.string("email")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Where the file goes, and whether it is already there
    // ------------------------------------------------------------------------------------------------------------

    /** Where the file is written, or the result to report instead of writing it. */
    private suspend fun chooseTarget(request: UploadRequest, file: File): Target {
        val localHash by lazy { DropboxContentHash.of(file) }
        var copy = 0
        while (true) {
            val name = if (copy == 0) request.displayName else copyName(request.displayName, copy)
            val path = pathFor(request.subfolder, name)
            val existing = when (val step = metadataOf(path)) {
                is Step.Ok -> step.value
                is Step.Stop -> return Target.Done(step.result)
            } ?: return Target.Write(path, overwrite = false)

            if (existing.contentHash == localHash) return Target.Done(UploadResult.Stored(existing.id, existing.size))
            when (request.conflict) {
                ConflictPolicy.SKIP -> {
                    return Target.Done(UploadResult.Stored(existing.id, existing.size))
                }

                ConflictPolicy.REPLACE -> {
                    return Target.Write(path, overwrite = true)
                }

                ConflictPolicy.KEEP_BOTH -> {
                    copy++
                    if (copy > MAX_COPIES) return Target.Done(UploadResult.Failed(DropboxReasons.CONFLICT))
                }
            }
        }
    }

    /** The file at [path], or null when there is none. A folder at the path is refused. */
    private suspend fun metadataOf(path: String): Step<Existing?> {
        val body = buildJsonObject { put("path", path) }.toString().toByteArray(Charsets.UTF_8)
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = "$rpcBase/files/get_metadata",
                headers = authorized(token),
                body = HttpBody.bytes(JSON_TYPE, body),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Step.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Step.Stop(UploadResult.Retry(DropboxReasons.NETWORK))
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.isSuccess -> {
                        val json = DropboxJson.objectOf(reply)
                        val id = json.string("id")
                        if (json.string(".tag") != "file" || id == null) {
                            Step.Stop(UploadResult.Failed(DropboxReasons.PATH_REFUSED))
                        } else {
                            Step.Ok(Existing(id, json.string("content_hash"), json.long("size")))
                        }
                    }

                    reply.errorSummary().startsWith("path/not_found") -> {
                        Step.Ok(null)
                    }

                    else -> {
                        Step.Stop(failureFor(reply))
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // One request for a small file
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun single(request: UploadRequest, commit: Commit, total: Long): UploadResult {
        val arg = buildJsonObject {
            put("path", commit.path)
            put("mode", commit.mode)
            put("autorename", false)
            put("strict_conflict", false)
        }
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = "$contentBase/files/upload",
                headers = authorized(token) + ("Dropbox-API-Arg" to apiArg(arg)),
                body = HttpBody.fileRange(OCTET_STREAM, request.file, 0, total),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> exchange.result

            // The file may have been created and only the reply lost; the next attempt's content check finds it.
            is Exchange.Lost -> UploadResult.Retry(DropboxReasons.NETWORK)

            is Exchange.Reply -> if (exchange.reply.isSuccess) stored(exchange.reply) else failureFor(exchange.reply)
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Upload sessions: a start, appends of [chunkBytes], and a finish that commits the file
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun session(request: UploadRequest, commit: Commit, total: Long): UploadResult {
        val first = minOf(chunkBytes, total)
        val arg = buildJsonObject { put("close", false) }
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = "$contentBase/files/upload_session/start",
                headers = authorized(token) + ("Dropbox-API-Arg" to apiArg(arg)),
                body = HttpBody.fileRange(OCTET_STREAM, request.file, 0, first),
            )
        }
        val reply = when (exchange) {
            is Exchange.Stop -> return exchange.result
            is Exchange.Lost -> return UploadResult.Retry(DropboxReasons.NETWORK)
            is Exchange.Reply -> exchange.reply
        }
        if (!reply.isSuccess) return failureFor(reply)
        val session = DropboxJson.objectOf(reply).string("session_id")
            ?: return UploadResult.Retry(DropboxReasons.BAD_REPLY)
        request.onProgress(first)
        return transfer(session, first, request, commit, total)
    }

    /**
     * Sends the bytes from [startOffset] to the end, one request per chunk, and commits on the last one.
     *
     * Dropbox answers an `incorrect_offset` error with the offset it really holds, which is how a chunk whose reply was lost is
     * recognised: the transfer continues from that offset rather than sending the bytes twice. A dropped connection or a server
     * error is retried in place; after [maxTransferFailures] of them, or a rate limit, the attempt ends with [UploadResult.Partial]
     * so the queue keeps the session and the next attempt resumes it.
     */
    private suspend fun transfer(
        session: String,
        startOffset: Long,
        request: UploadRequest,
        commit: Commit,
        total: Long,
    ): UploadResult {
        var offset = startOffset
        var failures = 0
        while (true) {
            val last = total - offset <= chunkBytes
            val length = if (last) total - offset else chunkBytes
            val at = offset
            val exchange = send { token ->
                HttpCall(
                    method = "POST",
                    url = if (last) "$contentBase/files/upload_session/finish" else "$contentBase/files/upload_session/append_v2",
                    headers = authorized(token) +
                        ("Dropbox-API-Arg" to apiArg(if (last) finishArg(session, at, commit) else appendArg(session, at))),
                    body = HttpBody.fileRange(OCTET_STREAM, request.file, at, length),
                )
            }
            when (exchange) {
                is Exchange.Stop -> {
                    return stopped(exchange.result, request.contentHash, session, offset)
                }

                is Exchange.Lost -> {
                    if (++failures > maxTransferFailures) {
                        return UploadResult.Partial(tokenOf(request.contentHash, session, offset), offset)
                    }
                    backoff(failures)
                }

                is Exchange.Reply -> {
                    val reply = exchange.reply
                    when {
                        reply.isSuccess && last -> {
                            return stored(reply)
                        }

                        reply.isSuccess -> {
                            offset += length
                            request.onProgress(offset)
                        }

                        reply.errorSummary().startsWith("incorrect_offset") -> {
                            val correct = DropboxJson.correctOffset(reply)
                            if (correct == null || correct < 0 || correct > total) {
                                return UploadResult.Failed(DropboxReasons.BAD_REPLY)
                            }
                            // The same offset again would loop forever; a repeated answer counts as a failure.
                            if (correct == offset) {
                                if (++failures > maxTransferFailures) {
                                    return UploadResult.Partial(tokenOf(request.contentHash, session, offset), offset)
                                }
                                backoff(failures)
                            }
                            offset = correct
                            request.onProgress(offset)
                        }

                        sessionGone(reply) -> {
                            return UploadResult.Retry(DropboxReasons.SESSION_EXPIRED)
                        }

                        else -> {
                            val failed = failureFor(reply)
                            if (failed !is UploadResult.Retry) return failed
                            // A name that appeared after the check is not retried here: the attempt ends, and the next one plans the
                            // name again under the policy.
                            if (failed.reasonKey == DropboxReasons.CONFLICT) return failed
                            // A rate limit or an outage that named a wait keeps the session and ends the attempt, with that wait. A
                            // dropped chunk does the same after its retries.
                            val wait = failed.afterMillis
                            if (wait != null || reply.code == HTTP_TOO_MANY_REQUESTS || ++failures > maxTransferFailures) {
                                return UploadResult.Partial(tokenOf(request.contentHash, session, offset), offset, afterMillis = wait)
                            }
                            backoff(failures)
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Requests and replies
    // ------------------------------------------------------------------------------------------------------------

    /**
     * Sends the call [build] makes with the current access token. A 401 refreshes the token and tries once more; a second 401 means
     * the sign-in no longer works.
     */
    private suspend fun send(
        purpose: EgressPurpose = EgressPurpose.DESTINATION_UPLOAD,
        build: (accessToken: String) -> HttpCall,
    ): Exchange {
        var forceRefresh = false
        var rejected: String? = null
        for (attempt in 1..2) {
            val token = when (val granted = tokens.accessToken(forceRefresh, rejected)) {
                is AccessToken.Granted -> granted.value
                is AccessToken.Refused -> return Exchange.Stop(granted.result)
            }
            when (val result = http.send(purpose, build(token))) {
                is EgressResult.Blocked -> return Exchange.Stop(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
                is EgressResult.Failed -> return Exchange.Lost(result.cause)
                is EgressResult.Sent -> if (result.value.code != HTTP_UNAUTHORIZED) return Exchange.Reply(result.value)
            }
            forceRefresh = true
            rejected = token
        }
        return Exchange.Stop(UploadResult.NeedsSignIn)
    }

    /** What a refusal means for the queue (the brief's error table, from Dropbox's documented error summaries). */
    private fun failureFor(reply: HttpReply): UploadResult {
        val summary = reply.errorSummary()
        val retryAfter = DropboxJson.retryAfterMillis(reply)
        return when {
            summary.contains("insufficient_space") -> {
                UploadResult.Failed(DropboxReasons.STORAGE_FULL)
            }

            summary.contains("malformed_path") -> {
                UploadResult.Failed(DropboxReasons.PATH_REFUSED)
            }

            reply.code == HTTP_TOO_MANY_REQUESTS || summary.contains("too_many_write_operations") -> {
                UploadResult.Retry(DropboxReasons.RATE_LIMITED, retryAfter)
            }

            // A file of that name appeared after the check: the next attempt checks again and applies the policy.
            summary.contains("path/conflict") -> {
                UploadResult.Retry(DropboxReasons.CONFLICT)
            }

            reply.code >= HTTP_SERVER_ERROR -> {
                UploadResult.Retry(DropboxReasons.UNAVAILABLE, retryAfter)
            }

            else -> {
                UploadResult.Failed(DropboxReasons.REFUSED)
            }
        }
    }

    /** An upload session Dropbox no longer knows (it closes after a while): the transfer starts again. */
    private fun sessionGone(reply: HttpReply): Boolean {
        val summary = reply.errorSummary()
        return reply.code == HTTP_CONFLICT &&
            (summary.contains("lookup") || summary.contains("not_found") || summary.contains("closed"))
    }

    private fun isSessionLost(result: UploadResult): Boolean =
        result is UploadResult.Retry && result.reasonKey == DropboxReasons.SESSION_EXPIRED

    private fun stored(reply: HttpReply): UploadResult {
        val json = DropboxJson.objectOf(reply)
        val id = json.string("id") ?: return UploadResult.Retry(DropboxReasons.BAD_REPLY)
        return UploadResult.Stored(remoteId = id, remoteSize = json.long("size"))
    }

    /**
     * A stop in the middle of a transfer keeps the session when trying again later can still finish it. The service's wait travels
     * with it, so the next attempt does not start before the service asked.
     */
    private fun stopped(result: UploadResult, contentHash: String, session: String, offset: Long): UploadResult =
        if (result is UploadResult.Retry) {
            UploadResult.Partial(tokenOf(contentHash, session, offset), offset, afterMillis = result.afterMillis)
        } else {
            result
        }

    /** The token a session is resumed by: the content hash it was made for, the session id and the offset reached. */
    private fun tokenOf(contentHash: String, session: String, offset: Long): String =
        "$contentHash$TOKEN_SEPARATOR$session:$offset"

    /** The session a [token] names, or null for a token this build did not make (one without the content hash). */
    private fun sessionTokenOf(token: String?): SessionToken? {
        if (token == null) return null
        val cut = token.lastIndexOf(':')
        if (cut <= 0) return null
        val offset = token.substring(cut + 1).toLongOrNull() ?: return null
        if (offset < 0) return null
        val head = token.substring(0, cut)
        val bar = head.indexOf(TOKEN_SEPARATOR)
        if (bar <= 0) return null
        return SessionToken(contentHash = head.substring(0, bar), session = head.substring(bar + 1), offset = offset)
    }

    /**
     * Waits before a transfer's next try inside the attempt: 1 s, 2 s, 4 s, capped, so a busy service is given a moment instead of the
     * same request again straight away.
     */
    private suspend fun backoff(failures: Int) {
        delay(minOf(RETRY_CAP_MILLIS, RETRY_BASE_MILLIS shl (failures - 1).coerceIn(0, MAX_BACKOFF_SHIFT)))
    }

    private fun appendArg(session: String, offset: Long): JsonObject = buildJsonObject {
        putJsonObject("cursor") {
            put("session_id", session)
            put("offset", offset)
        }
        put("close", false)
    }

    private fun finishArg(session: String, offset: Long, commit: Commit): JsonObject = buildJsonObject {
        putJsonObject("cursor") {
            put("session_id", session)
            put("offset", offset)
        }
        putJsonObject("commit") {
            put("path", commit.path)
            put("mode", commit.mode)
            put("autorename", false)
            put("strict_conflict", false)
        }
    }

    private fun authorized(token: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

    private class Existing(val id: String, val contentHash: String?, val size: Long?)

    private class Commit(val path: String, val overwrite: Boolean) {
        val mode: String get() = if (overwrite) "overwrite" else "add"
    }

    private class SessionToken(val contentHash: String, val session: String, val offset: Long)

    private sealed interface Target {
        data class Write(val path: String, val overwrite: Boolean) : Target

        data class Done(val result: UploadResult) : Target
    }

    private sealed interface Step<out T> {
        class Ok<T>(val value: T) : Step<T>

        class Stop(val result: UploadResult) : Step<Nothing>
    }

    private sealed interface Exchange {
        class Reply(val reply: HttpReply) : Exchange

        class Lost(val cause: Throwable) : Exchange

        class Stop(val result: UploadResult) : Exchange
    }

    companion object {
        /** Dropbox takes upload-session chunks of any size; the queue's memory cost is one of these. */
        const val DEFAULT_CHUNK_BYTES = 8L * 1024 * 1024

        /** The largest file sent in one request; anything larger goes through an upload session. */
        const val SINGLE_MAX_BYTES = 8L * 1024 * 1024

        /** Dropped chunks one attempt survives before handing the session back to the queue. */
        const val MAX_TRANSFER_FAILURES = 3

        /** How many "name (n).ext" copies KEEP_BOTH looks through before it gives up. */
        const val MAX_COPIES = 100

        /** The first wait inside an attempt, doubled after each failure up to [RETRY_CAP_MILLIS]. */
        const val RETRY_BASE_MILLIS = 1_000L
        const val RETRY_CAP_MILLIS = 16_000L
        private const val MAX_BACKOFF_SHIFT = 10

        /** Separates a resume token's content hash from its session id. A hex hash never contains it. */
        private const val TOKEN_SEPARATOR = '|'

        private const val JSON_TYPE = "application/json"
        private const val OCTET_STREAM = "application/octet-stream"
        private const val NULL_BODY = "null"

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_CONFLICT = 409
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVER_ERROR = 500

        /** The path of a file in the app folder: `/<subfolder>/<name>`. Empty segments of [subfolder] are dropped. */
        internal fun pathFor(subfolder: String?, name: String): String {
            val segments = subfolder.orEmpty().split('/').map(String::trim).filter(String::isNotEmpty)
            return "/" + (segments + name).joinToString("/")
        }

        /** "Scan.pdf" becomes "Scan (2).pdf" for copy 2; a name with no extension gets the suffix at its end. */
        internal fun copyName(name: String, copy: Int): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) "${name.substring(0, dot)} ($copy)${name.substring(dot)}" else "$name ($copy)"
        }

        /**
         * Dropbox's `Dropbox-API-Arg` header: JSON with every character outside printable ASCII escaped as `\uXXXX`, because a
         * header value must be ASCII.
         */
        internal fun apiArg(arg: JsonObject): String = buildString {
            arg.toString().forEach { char ->
                if (char.code < 0x7F) append(char) else append("\\u%04x".format(char.code))
            }
        }
    }
}
