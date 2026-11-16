// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.destinations.box.BoxJson.array
import app.openscanner.destinations.box.BoxJson.long
import app.openscanner.destinations.box.BoxJson.obj
import app.openscanner.destinations.box.BoxJson.string
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Box's HTTP API, as much of it as an upload needs (FR-SND-009, NFR-REL-003).
 *
 * Files go into `OpenScanner/<subfolder>` under the root. One [upload] is one attempt from the queue:
 * 1. the folders are found or created, and their ids cached in memory (a stale id is answered with a retry, never a file);
 * 2. the name is checked with an OPTIONS preflight: a file already holding it with the same SHA-1 is reported as stored, so a retry
 *    never makes a second copy; otherwise the [ConflictPolicy] decides between a copy named "name (n).ext", a new version of the
 *    file, or the existing file;
 * 3. a session left by an earlier attempt is continued from the parts Box holds;
 * 4. a file under [singleMaxBytes] goes up in one multipart request, a larger one through an upload session, one part at a time,
 *    and is committed with the digest of the whole file.
 *
 * Every request goes through [EgressHttp] as [EgressPurpose.DESTINATION_UPLOAD] (the sign-in as `DESTINATION_AUTH`). The access
 * token rides in the `Authorization` header, which neither this class nor the ledger ever writes down.
 */
internal class BoxClient(
    private val http: EgressHttp,
    private val tokens: AccessTokenSource,
    private val apiBase: String = BoxSettings.API_BASE,
    private val uploadBase: String = BoxSettings.UPLOAD_BASE,
    private val singleMaxBytes: Long = SINGLE_MAX_BYTES,
    private val maxTransferFailures: Int = MAX_TRANSFER_FAILURES,
    private val pageSize: Int = PAGE_SIZE,
) {
    /** Folder ids by path (`OpenScanner`, `OpenScanner/Receipts`). Memory only: a stale id costs one retry, never a file. */
    private val folderIds = ConcurrentHashMap<String, String>()

    suspend fun upload(request: UploadRequest): UploadResult {
        val file = request.file
        if (!file.isFile) return UploadResult.Failed(BoxReasons.FILE_MISSING)
        val total = file.length()

        val folder = when (val step = folderFor(request.subfolder)) {
            is Step.Ok -> step.value
            is Step.Stop -> return step.result
        }
        // Read at most once per attempt: a same-name conflict needs it to tell a retry from a copy, and a single-request upload sends it.
        val localSha1 = lazy { BoxDigest.sha1Hex(file) }
        val target = when (val chosen = chooseTarget(request, localSha1, folder)) {
            is Target.Done -> return chosen.result
            is Target.Write -> chosen
        }

        val resume = resumeOf(request.resumeToken)
        if (resume != null) {
            val result = resumeSession(resume, request, total)
            if (!isSessionLost(result)) return result
        }
        return if (total < singleMaxBytes) single(request, target, total, localSha1) else chunked(request, target, total)
    }

    /** The display name of the signed-in account, or null when Box does not say. Read once after the sign-in. */
    suspend fun accountName(): String? {
        val exchange = send(EgressPurpose.DESTINATION_AUTH) { token ->
            HttpCall(method = "GET", url = "$apiBase/users/me", headers = authorized(token))
        }
        val reply = (exchange as? Exchange.Reply)?.reply ?: return null
        if (!reply.isSuccess) return null
        val json = BoxJson.objectOf(reply)
        return json.string("name") ?: json.string("login")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Folders
    // ------------------------------------------------------------------------------------------------------------

    /** `OpenScanner` under the root and then each segment of [subfolder], found or created in turn. Returns the innermost id. */
    private suspend fun folderFor(subfolder: String?): Step<String> {
        val segments = subfolder.orEmpty().split('/').map(String::trim).filter(String::isNotEmpty)
        var parent = ROOT_FOLDER_ID
        var path = ""
        for (name in listOf(ROOT_FOLDER) + segments) {
            path = if (path.isEmpty()) name else "$path/$name"
            val known = folderIds[path]
            if (known != null) {
                parent = known
                continue
            }
            when (val step = findOrCreateFolder(name, parent)) {
                is Step.Ok -> {
                    folderIds[path] = step.value
                    parent = step.value
                }

                is Step.Stop -> {
                    return step
                }
            }
        }
        return Step.Ok(parent)
    }

    private suspend fun findOrCreateFolder(name: String, parent: String): Step<String> {
        when (val found = findFolder(name, parent)) {
            is Step.Stop -> return found
            is Step.Ok -> found.value?.let { return Step.Ok(it) }
        }
        val body = buildJsonObject {
            put("name", name)
            putJsonObject("parent") { put("id", parent) }
        }.toString().toByteArray(Charsets.UTF_8)
        val exchange = send { token ->
            HttpCall(method = "POST", url = "$apiBase/folders", headers = authorized(token), body = HttpBody.bytes(JSON_TYPE, body))
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Step.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.isSuccess -> {
                        val id = BoxJson.objectOf(reply).string("id")
                        if (id != null && isSafeId(id)) Step.Ok(id) else Step.Stop(UploadResult.Retry(BoxReasons.BAD_REPLY))
                    }

                    // The folder was made meanwhile, by another attempt or by the person: use it.
                    reply.code == HTTP_CONFLICT -> {
                        val id = BoxJson.conflictOf(reply)?.string("id")
                        if (id != null && isSafeId(id)) Step.Ok(id) else Step.Stop(failureFor(reply))
                    }

                    else -> {
                        Step.Stop(failureFor(reply))
                    }
                }
            }
        }
    }

    /** The folder called [name] under [parent], found by paging through the parent's items; null when there is none. */
    private suspend fun findFolder(name: String, parent: String): Step<String?> {
        var offset = 0
        while (true) {
            val page = offset
            val exchange = send { token ->
                HttpCall(
                    method = "GET",
                    url = UrlCodec.url(
                        "$apiBase/folders/$parent/items",
                        listOf("fields" to "name,type", "limit" to pageSize.toString(), "offset" to page.toString()),
                    ),
                    headers = authorized(token),
                )
            }
            val reply = when (exchange) {
                is Exchange.Stop -> return Step.Stop(exchange.result)
                is Exchange.Lost -> return Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))
                is Exchange.Reply -> exchange.reply
            }
            if (!reply.isSuccess) return Step.Stop(failureFor(reply))
            val json = BoxJson.objectOf(reply)
            val entries = json.array("entries").orEmpty()
            for (entry in entries) {
                val item = entry as? JsonObject ?: continue
                if (item.string("type") == "folder" && item.string("name").equals(name, ignoreCase = true)) {
                    val id = item.string("id")
                    if (id != null && isSafeId(id)) return Step.Ok(id)
                }
            }
            offset += entries.size
            val total = json.long("total_count") ?: 0L
            if (entries.isEmpty() || offset >= total) return Step.Ok(null)
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Where the file goes, and whether the name is already taken
    // ------------------------------------------------------------------------------------------------------------

    /** Where the file is written, or the result to report instead of writing it. */
    private suspend fun chooseTarget(request: UploadRequest, localSha1: Lazy<String>, folderId: String): Target {
        var copy = 0
        while (true) {
            val name = if (copy == 0) request.displayName else copyName(request.displayName, copy)
            val conflict = when (val step = preflight(name, folderId)) {
                is Step.Ok -> step.value
                is Step.Stop -> return Target.Done(step.result)
            } ?: return Target.Write(name, folderId, replaceId = null)

            if (!conflict.isFile) {
                // A folder holds the name: nothing can be replaced, so only a copy under another name is possible.
                if (request.conflict != ConflictPolicy.KEEP_BOTH) return Target.Done(UploadResult.Failed(BoxReasons.REFUSED))
            } else {
                val remoteSha1 = when (val step = sha1Of(conflict)) {
                    is Step.Ok -> step.value
                    is Step.Stop -> return Target.Done(step.result)
                }
                if (remoteSha1 != null && remoteSha1 == localSha1.value) {
                    return Target.Done(UploadResult.Stored(conflict.id, conflict.size))
                }
                when (request.conflict) {
                    ConflictPolicy.SKIP -> return Target.Done(UploadResult.Stored(conflict.id, conflict.size))
                    ConflictPolicy.REPLACE -> return Target.Write(name, folderId, replaceId = conflict.id)
                    ConflictPolicy.KEEP_BOTH -> Unit
                }
            }
            copy++
            if (copy > MAX_COPIES) return Target.Done(UploadResult.Failed(BoxReasons.CONFLICT))
        }
    }

    /** The item already called [name] in [folderId], or null when the name is free. Box answers an OPTIONS preflight with a 409 for a taken name. */
    private suspend fun preflight(name: String, folderId: String): Step<Conflict?> {
        val body = buildJsonObject {
            put("name", name)
            putJsonObject("parent") { put("id", folderId) }
        }.toString().toByteArray(Charsets.UTF_8)
        val exchange = send { token ->
            HttpCall(
                method = "OPTIONS",
                url = "$apiBase/files/content",
                headers = authorized(token),
                body = HttpBody.bytes(JSON_TYPE, body),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Step.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.isSuccess -> {
                        Step.Ok(null)
                    }

                    reply.code == HTTP_CONFLICT -> {
                        val conflict = BoxJson.conflictOf(reply)?.let { conflictFrom(it) }
                        if (conflict != null) Step.Ok(conflict) else Step.Stop(failureFor(reply))
                    }

                    else -> {
                        Step.Stop(failureFor(reply))
                    }
                }
            }
        }
    }

    private fun conflictFrom(item: JsonObject): Conflict? {
        val id = item.string("id")?.takeIf { isSafeId(it) } ?: return null
        return Conflict(id = id, isFile = item.string("type") == "file", sha1 = item.string("sha1"), size = item.long("size"))
    }

    /** The SHA-1 of the file already holding a name: from the conflict when Box sent it, otherwise read from the file. */
    private suspend fun sha1Of(conflict: Conflict): Step<String?> {
        conflict.sha1?.let { return Step.Ok(it) }
        val exchange = send { token ->
            HttpCall(
                method = "GET",
                url = UrlCodec.url("$apiBase/files/${conflict.id}", listOf("fields" to "sha1")),
                headers = authorized(token),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> Step.Stop(exchange.result)

            is Exchange.Lost -> Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))

            is Exchange.Reply -> if (exchange.reply.isSuccess) {
                Step.Ok(BoxJson.objectOf(exchange.reply).string("sha1"))
            } else {
                Step.Stop(failureFor(exchange.reply))
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // One multipart request for a small file
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun single(request: UploadRequest, target: Target.Write, total: Long, localSha1: Lazy<String>): UploadResult {
        val sha1 = localSha1.value
        val attributes = buildJsonObject {
            put("name", target.name)
            if (target.replaceId == null) putJsonObject("parent") { put("id", target.folderId) }
        }.toString()
        val url = if (target.replaceId == null) {
            "$uploadBase/files/content"
        } else {
            "$uploadBase/files/${target.replaceId}/content"
        }
        return when (val exchange = multipart(url, attributes, target.name, request.file, total, sha1)) {
            is Exchange.Stop -> exchange.result
            is Exchange.Lost -> UploadResult.Retry(BoxReasons.NETWORK)
            is Exchange.Reply -> if (exchange.reply.isSuccess) storedEntry(exchange.reply) else failureFor(exchange.reply)
        }
    }

    /** A `multipart/form-data` request: the `attributes` part first, as Box requires, then the file. */
    private suspend fun multipart(
        url: String,
        attributes: String,
        fileName: String,
        file: File,
        total: Long,
        sha1: String,
    ): Exchange {
        val boundary = "os_box_" + java.util.UUID.randomUUID().toString().replace("-", "")
        val head = (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"attributes\"\r\n" +
                "Content-Type: application/json\r\n\r\n" +
                attributes + "\r\n" +
                "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"${quotedSafe(fileName)}\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        ).toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val media = HttpBody.fileRange(OCTET_STREAM, file, 0, total)
        val body = HttpBody("multipart/form-data; boundary=$boundary", head.size + total + tail.size) { out ->
            out.write(head)
            media.write(out)
            out.write(tail)
        }
        return send { token ->
            HttpCall(
                method = "POST",
                url = url,
                // Box checks the file against this SHA-1 and refuses the upload on a mismatch.
                headers = authorized(token) + ("Content-MD5" to sha1),
                body = body,
            )
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Upload sessions: a session, one PUT per part, then a commit with the digest of the whole file
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun chunked(request: UploadRequest, target: Target.Write, total: Long): UploadResult {
        val session = when (val step = createSession(target, total)) {
            is Step.Ok -> step.value
            is Step.Stop -> return step.result
        }
        return finishSession(session.id, session.partSize, request, total, mutableMapOf())
    }

    private suspend fun createSession(target: Target.Write, total: Long): Step<Session> {
        val url: String
        val body = buildJsonObject {
            if (target.replaceId == null) {
                put("folder_id", target.folderId)
                put("file_size", total)
                put("file_name", target.name)
            } else {
                put("file_size", total)
            }
        }.toString().toByteArray(Charsets.UTF_8)
        url = if (target.replaceId == null) {
            "$uploadBase/files/upload_sessions"
        } else {
            "$uploadBase/files/${target.replaceId}/upload_sessions"
        }
        val exchange = send { token ->
            HttpCall(method = "POST", url = url, headers = authorized(token), body = HttpBody.bytes(JSON_TYPE, body))
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Step.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                if (!reply.isSuccess) {
                    Step.Stop(failureFor(reply))
                } else {
                    val json = BoxJson.objectOf(reply)
                    val id = json.string("id")
                    val partSize = json.long("part_size")
                    if (id == null || !isSafeId(id) || partSize == null || partSize <= 0) {
                        Step.Stop(UploadResult.Retry(BoxReasons.BAD_REPLY))
                    } else {
                        Step.Ok(Session(id, partSize))
                    }
                }
            }
        }
    }

    /** A session the attempt resumes: the parts Box already holds are listed, the rest are sent, then the file is committed. */
    private suspend fun resumeSession(resume: SessionToken, request: UploadRequest, total: Long): UploadResult {
        val parts = when (val listed = listParts(resume.session)) {
            is Step.Ok -> listed.value
            is Step.Stop -> return listed.result
        }
        val result = finishSession(resume.session, resume.partSize, request, total, parts)
        // Box fixes a session's name when the session is made. A name taken since then makes the commit fail (409), and this session
        // cannot write the file under the name chosen for this attempt, so it is abandoned and the file starts again.
        return if (result is UploadResult.Retry && result.reasonKey == BoxReasons.CONFLICT) {
            UploadResult.Retry(BoxReasons.SESSION_EXPIRED)
        } else {
            result
        }
    }

    private suspend fun finishSession(
        session: String,
        partSize: Long,
        request: UploadRequest,
        total: Long,
        parts: MutableMap<Long, Part>,
    ): UploadResult {
        uploadParts(session, partSize, request, total, parts)?.let { return it }
        return commit(session, partSize, request.file, total, parts)
    }

    /**
     * Sends every part Box does not hold yet. Returns null when all parts are there, or the attempt's answer when it stops early:
     * a rate limit or a run of dropped parts keeps the session for the next attempt.
     */
    private suspend fun uploadParts(
        session: String,
        partSize: Long,
        request: UploadRequest,
        total: Long,
        parts: MutableMap<Long, Part>,
    ): UploadResult? {
        var failures = 0
        var offset = 0L
        while (offset < total) {
            if (!parts.containsKey(offset)) {
                val length = minOf(partSize, total - offset)
                when (val outcome = uploadPart(session, offset, length, total, request.file)) {
                    is PartOutcome.Sent -> {
                        parts[offset] = outcome.part
                        request.onProgress(bytesOf(parts))
                    }

                    PartOutcome.Gone -> {
                        return UploadResult.Retry(BoxReasons.SESSION_EXPIRED)
                    }

                    is PartOutcome.Limited -> {
                        return partial(session, partSize, parts, outcome.afterMillis)
                    }

                    // The same part is sent again: moving on would leave a hole that Box refuses at the commit.
                    PartOutcome.Lost -> {
                        if (++failures > maxTransferFailures) return partial(session, partSize, parts)
                        backoff(failures)
                        continue
                    }

                    is PartOutcome.Stop -> {
                        return stopped(outcome.result, session, partSize, parts)
                    }
                }
            }
            offset += partSize
        }
        return null
    }

    private suspend fun uploadPart(session: String, offset: Long, length: Long, total: Long, file: File): PartOutcome {
        val digest = BoxDigest.sha1Base64(file, offset, length)
        val exchange = send { token ->
            HttpCall(
                method = "PUT",
                url = "$uploadBase/files/upload_sessions/$session",
                headers = authorized(token) +
                    mapOf("Content-Range" to "bytes $offset-${offset + length - 1}/$total", "Digest" to "sha=$digest"),
                body = HttpBody.fileRange(OCTET_STREAM, file, offset, length),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                PartOutcome.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                PartOutcome.Lost
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.isSuccess -> {
                        val partId = BoxJson.objectOf(reply).obj("part")?.string("part_id")
                        if (partId != null && isSafeId(partId)) {
                            PartOutcome.Sent(Part(partId, offset, length))
                        } else {
                            PartOutcome.Stop(UploadResult.Retry(BoxReasons.BAD_REPLY))
                        }
                    }

                    reply.code == HTTP_NOT_FOUND -> {
                        PartOutcome.Gone
                    }

                    reply.code == HTTP_TOO_MANY_REQUESTS -> {
                        PartOutcome.Limited(BoxJson.retryAfterMillis(reply))
                    }

                    reply.code >= HTTP_SERVER_ERROR -> {
                        BoxJson.retryAfterMillis(reply)
                            ?.let { PartOutcome.Limited(it) } ?: PartOutcome.Lost
                    }

                    else -> {
                        PartOutcome.Stop(failureFor(reply))
                    }
                }
            }
        }
    }

    /** The parts Box holds for [session], by offset. A session Box has forgotten is reported as expired. */
    private suspend fun listParts(session: String): Step<MutableMap<Long, Part>> {
        val found = LinkedHashMap<Long, Part>()
        var offset = 0
        while (true) {
            val page = offset
            val exchange = send { token ->
                HttpCall(
                    method = "GET",
                    url = UrlCodec.url(
                        "$uploadBase/files/upload_sessions/$session/parts",
                        listOf("offset" to page.toString(), "limit" to pageSize.toString()),
                    ),
                    headers = authorized(token),
                )
            }
            val reply = when (exchange) {
                is Exchange.Stop -> return Step.Stop(exchange.result)
                is Exchange.Lost -> return Step.Stop(UploadResult.Retry(BoxReasons.NETWORK))
                is Exchange.Reply -> exchange.reply
            }
            if (reply.code == HTTP_NOT_FOUND) return Step.Stop(UploadResult.Retry(BoxReasons.SESSION_EXPIRED))
            if (!reply.isSuccess) return Step.Stop(failureFor(reply))
            val json = BoxJson.objectOf(reply)
            val entries = json.array("entries").orEmpty()
            for (entry in entries) {
                val item = entry as? JsonObject ?: continue
                val partId = item.string("part_id")?.takeIf { isSafeId(it) } ?: continue
                val partOffset = item.long("offset") ?: continue
                val partSize = item.long("size") ?: continue
                found[partOffset] = Part(partId, partOffset, partSize)
            }
            offset += entries.size
            val total = json.long("total_count") ?: 0L
            if (entries.isEmpty() || offset >= total) return Step.Ok(found)
        }
    }

    /** Commits the parts. A 202 means Box is still assembling the file: the session stays, and the next attempt commits again. */
    private suspend fun commit(
        session: String,
        partSize: Long,
        file: File,
        total: Long,
        parts: Map<Long, Part>,
    ): UploadResult {
        val digest = BoxDigest.sha1Base64(file, 0, total)
        val body = buildJsonObject {
            putJsonArray("parts") {
                for (part in parts.values.sortedBy { it.offset }) {
                    add(
                        buildJsonObject {
                            put("part_id", part.id)
                            put("offset", part.offset)
                            put("size", part.size)
                        },
                    )
                }
            }
        }.toString().toByteArray(Charsets.UTF_8)
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = "$uploadBase/files/upload_sessions/$session/commit",
                headers = authorized(token) + ("Digest" to "sha=$digest"),
                body = HttpBody.bytes(JSON_TYPE, body),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                stopped(exchange.result, session, partSize, parts)
            }

            is Exchange.Lost -> {
                partial(session, partSize, parts)
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    // Box is still assembling the file: the wait it names (Retry-After) is honoured before the next commit.
                    reply.code == HTTP_ACCEPTED -> partial(session, partSize, parts, BoxJson.retryAfterMillis(reply))

                    reply.isSuccess -> storedEntry(reply)

                    reply.code == HTTP_NOT_FOUND -> UploadResult.Retry(BoxReasons.SESSION_EXPIRED)

                    else -> failureFor(reply)
                }
            }
        }
    }

    private fun partial(session: String, partSize: Long, parts: Map<Long, Part>, afterMillis: Long? = null): UploadResult.Partial =
        UploadResult.Partial(resumeToken = tokenOf(session, partSize), sentBytes = bytesOf(parts), afterMillis = afterMillis)

    /**
     * A stop in the middle of a transfer keeps the session when trying again later can still finish it. The service's wait travels
     * with it, so the next attempt does not start before the service asked.
     */
    private fun stopped(result: UploadResult, session: String, partSize: Long, parts: Map<Long, Part>): UploadResult =
        if (result is UploadResult.Retry) partial(session, partSize, parts, result.afterMillis) else result

    private fun bytesOf(parts: Map<Long, Part>): Long = parts.values.sumOf { it.size }

    /**
     * Waits before a lost part is sent again: 1 s, 2 s, 4 s, capped, so a busy service is given a moment instead of the same request
     * straight away.
     */
    private suspend fun backoff(failures: Int) {
        delay(minOf(RETRY_CAP_MILLIS, RETRY_BASE_MILLIS shl (failures - 1).coerceIn(0, MAX_BACKOFF_SHIFT)))
    }

    private fun tokenOf(session: String, partSize: Long): String = "$session:$partSize"

    private fun resumeOf(token: String?): SessionToken? {
        if (token == null) return null
        val cut = token.lastIndexOf(':')
        if (cut <= 0) return null
        val session = token.substring(0, cut)
        val partSize = token.substring(cut + 1).toLongOrNull()?.takeIf { it > 0 } ?: return null
        return if (isSafeId(session)) SessionToken(session, partSize) else null
    }

    private fun isSessionLost(result: UploadResult): Boolean =
        result is UploadResult.Retry && result.reasonKey == BoxReasons.SESSION_EXPIRED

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

    /** What a refusal means for the queue (the brief's error table, from Box's documented codes). */
    private fun failureFor(reply: HttpReply): UploadResult {
        val code = BoxJson.errorCode(reply)
        val retryAfter = BoxJson.retryAfterMillis(reply)
        return when {
            // A folder or parent the app had found is gone: forget every cached id, and the next attempt finds or creates them again.
            reply.code == HTTP_NOT_FOUND -> {
                folderIds.clear()
                UploadResult.Retry(BoxReasons.FOLDER_GONE)
            }

            code == "storage_limit_exceeded" || reply.code == HTTP_INSUFFICIENT_STORAGE -> {
                UploadResult.Failed(BoxReasons.STORAGE_FULL)
            }

            code == "item_name_invalid" || code == "item_name_too_long" -> {
                UploadResult.Failed(BoxReasons.NAME_REFUSED)
            }

            code == "file_size_limit_exceeded" -> {
                UploadResult.Failed(BoxReasons.FILE_TOO_LARGE)
            }

            reply.code == HTTP_TOO_MANY_REQUESTS -> {
                UploadResult.Retry(BoxReasons.RATE_LIMITED, retryAfter)
            }

            reply.code == HTTP_CONFLICT -> {
                UploadResult.Retry(BoxReasons.CONFLICT)
            }

            reply.code >= HTTP_SERVER_ERROR -> {
                UploadResult.Retry(BoxReasons.UNAVAILABLE, retryAfter)
            }

            else -> {
                UploadResult.Failed(BoxReasons.REFUSED)
            }
        }
    }

    private fun storedEntry(reply: HttpReply): UploadResult {
        val entry = BoxJson.firstEntry(reply) ?: return UploadResult.Retry(BoxReasons.BAD_REPLY)
        val id = entry.string("id") ?: return UploadResult.Retry(BoxReasons.BAD_REPLY)
        return UploadResult.Stored(remoteId = id, remoteSize = entry.long("size"))
    }

    private fun authorized(token: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

    private sealed interface Exchange {
        class Reply(val reply: HttpReply) : Exchange

        class Lost(val cause: Throwable) : Exchange

        class Stop(val result: UploadResult) : Exchange
    }

    private sealed interface Step<out T> {
        class Ok<T>(val value: T) : Step<T>

        class Stop(val result: UploadResult) : Step<Nothing>
    }

    private sealed interface Target {
        data class Write(val name: String, val folderId: String, val replaceId: String?) : Target

        data class Done(val result: UploadResult) : Target
    }

    private class Conflict(val id: String, val isFile: Boolean, val sha1: String?, val size: Long?)

    private class Session(val id: String, val partSize: Long)

    private class Part(val id: String, val offset: Long, val size: Long)

    private class SessionToken(val session: String, val partSize: Long)

    private sealed interface PartOutcome {
        class Sent(val part: Part) : PartOutcome

        data object Gone : PartOutcome

        /** A rate limit or an outage that named a wait: the attempt ends, and the queue waits for [afterMillis]. */
        class Limited(val afterMillis: Long?) : PartOutcome

        data object Lost : PartOutcome

        class Stop(val result: UploadResult) : PartOutcome
    }

    companion object {
        /**
         * A file this size or more goes through an upload session. Box takes a single request up to 50 MB and asks for chunked upload
         * above that; this client switches at 20 MB, well inside the single-request limit.
         */
        const val SINGLE_MAX_BYTES = 20L * 1024 * 1024

        /** Dropped parts one attempt survives before handing the session back to the queue. */
        const val MAX_TRANSFER_FAILURES = 3

        /** How many "name (n).ext" copies KEEP_BOTH looks through before it gives up. */
        const val MAX_COPIES = 100

        /** The first wait before a lost part is sent again, doubled after each failure up to [RETRY_CAP_MILLIS]. */
        const val RETRY_BASE_MILLIS = 1_000L
        const val RETRY_CAP_MILLIS = 16_000L
        private const val MAX_BACKOFF_SHIFT = 10

        /** Items per page when listing a folder or the parts of a session. */
        const val PAGE_SIZE = 1_000

        const val ROOT_FOLDER = "OpenScanner"

        /** Box's id of the root folder, which every upload path starts from. */
        const val ROOT_FOLDER_ID = "0"

        private const val JSON_TYPE = "application/json"
        private const val OCTET_STREAM = "application/octet-stream"

        private const val HTTP_ACCEPTED = 202
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_INSUFFICIENT_STORAGE = 507
        private const val HTTP_SERVER_ERROR = 500

        /** Box ids are numeric; session and part ids are alphanumeric. Anything else never reaches a URL. */
        internal fun isSafeId(id: String): Boolean =
            id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

        /** "Scan.pdf" becomes "Scan (2).pdf" for copy 2; a name with no extension gets the suffix at its end. */
        internal fun copyName(name: String, copy: Int): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) "${name.substring(0, dot)} ($copy)${name.substring(dot)}" else "$name ($copy)"
        }

        /** A file name safe inside a quoted multipart header: quotes and line breaks become underscores. */
        internal fun quotedSafe(name: String): String = name.replace('"', '_').replace('\r', '_').replace('\n', '_')
    }
}
