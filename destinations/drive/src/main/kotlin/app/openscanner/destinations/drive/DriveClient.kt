// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.destinations.drive.DriveJson.array
import app.openscanner.destinations.drive.DriveJson.long
import app.openscanner.destinations.drive.DriveJson.string
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Drive's REST v3 API, as much of it as an upload needs (FR-SND-006, FR-SND-014, NFR-REL-003, D5).
 *
 * One [upload] is one attempt from the queue:
 * 1. a resumable session left by an earlier attempt is asked how far it got, and continued;
 * 2. otherwise the folder `/OpenScanner/<subfolder>` is found or created (ids cached in memory only);
 * 3. a file already in that folder with the same content hash (`appProperties.os_hash`) is reported as stored, so a
 *    reply lost after Drive created the file never becomes a second copy, and a retry is never a conflict (D5);
 * 4. a file of the same name that is already there is handled by the [ConflictPolicy]: [ConflictPolicy.KEEP_BOTH] writes
 *    beside it under a free name ("Scan (2).pdf"), [ConflictPolicy.REPLACE] updates that file's content and hash, and
 *    [ConflictPolicy.SKIP] reports the existing file as stored;
 * 5. a file up to [multipartMaxBytes] goes up in one multipart request, a larger one through a resumable session in
 *    [chunkBytes] chunks, each confirmed by Drive before the next.
 *
 * Every request goes through [EgressHttp] as [EgressPurpose.DESTINATION_UPLOAD]. The access token rides in the
 * `Authorization` header, which neither this class nor the ledger ever writes down.
 */
internal class DriveClient(
    private val http: EgressHttp,
    private val tokens: AccessTokenSource,
    private val apiBase: String = DriveSettings.API_BASE,
    private val uploadBase: String = DriveSettings.UPLOAD_BASE,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    private val multipartMaxBytes: Long = MULTIPART_MAX_BYTES,
    private val maxTransferFailures: Int = MAX_TRANSFER_FAILURES,
    private val random: SecureRandom = SecureRandom(),
) {
    init {
        require(chunkBytes > 0 && chunkBytes % CHUNK_GRANULE == 0) { "Drive takes chunks in multiples of 256 KiB" }
    }

    /**
     * Folder ids by path (`OpenScanner`, `OpenScanner/Receipts`). Memory only: a stale id costs one retry, never a
     * file.
     */
    private val folderIds = ConcurrentHashMap<String, String>()

    /** Writes the exported file the queue prepared (FR-SND-006). */
    suspend fun upload(request: UploadRequest): UploadResult {
        val file = request.file
        if (!file.isFile) return UploadResult.Failed(DriveReasons.FILE_MISSING)
        val upload = DriveUpload(
            name = request.displayName,
            subfolder = request.subfolder,
            contentHash = request.contentHash,
            media = Media.file(request.mimeType, file),
            conflict = request.conflict,
            onProgress = request.onProgress,
        )
        return store(upload, resumeToken = request.resumeToken)
    }

    /**
     * Writes [upload] and reports what happened. [DriveUpload.convertTo] makes Drive turn the media into that Google type on
     * arrival, which is how a Doc or a Sheet is made from HTML or CSV. [resumeToken] is only ever given for a file.
     */
    internal suspend fun store(upload: DriveUpload, resumeToken: String?): UploadResult {
        val total = upload.media.length
        // A session made for other bytes (a file re-exported after an earlier attempt, say) is not continued: its offset would splice
        // two different files together. The token names the content it was made for, so only the same file resumes.
        resumeToken?.let { sessionOf(it, upload.contentHash) }?.let { session ->
            when (val status = status(session, total)) {
                is Status.Done -> return status.result

                is Status.At -> return transfer(session, upload, total, status.offset).withSession(upload.contentHash)

                is Status.Stop -> return status.result

                // A dropped status query leaves the session as it was; the queue keeps the token and asks again later.
                Status.Lost -> return UploadResult.Retry(DriveReasons.NETWORK)

                // Drive forgot the session (they last about a week). Start again; the hash check below still applies.
                Status.Expired -> Unit
            }
        }

        val folder = when (val step = folderFor(upload.subfolder)) {
            is Step.Ok -> step.value
            is Step.Stop -> return step.result
        }
        when (val existing = findByHash(folder, upload.contentHash)) {
            is Step.Ok -> existing.value?.let { return it }
            is Step.Stop -> return existing.result
        }
        val place = when (val step = placeFor(upload, folder)) {
            is Step.Ok -> step.value
            is Step.Stop -> return step.result
        }
        return if (total <= multipartMaxBytes) {
            multipart(upload, place, folder, total)
        } else {
            resumable(upload, place, folder, total)
        }
    }

    /** The session a [resumeToken] names, when the token was made for the file with [contentHash]; null for another file's or an older token. */
    private fun sessionOf(resumeToken: String, contentHash: String): String? {
        val prefix = contentHash + SESSION_SEPARATOR
        if (!resumeToken.startsWith(prefix)) return null
        return resumeToken.removePrefix(prefix).takeIf(::isTrustedSession)
    }

    /** The result with a session's token made to name the content it belongs to, so a later attempt can check it. */
    private fun UploadResult.withSession(contentHash: String): UploadResult =
        if (this is UploadResult.Partial) copy(resumeToken = contentHash + SESSION_SEPARATOR + resumeToken) else this

    /**
     * Waits before a transfer's next try inside the attempt: 1 s, 2 s, 4 s, capped. A busy service is given a moment, instead of the
     * same request again straight away.
     */
    private suspend fun backoff(failures: Int) {
        delay(minOf(RETRY_CAP_MILLIS, RETRY_BASE_MILLIS shl (failures - 1).coerceIn(0, MAX_BACKOFF_SHIFT)))
    }

    // ------------------------------------------------------------------------------------------------------------
    // Folders and the duplicate check
    // ------------------------------------------------------------------------------------------------------------

    /** `/OpenScanner` and then each segment of [subfolder], found or created in turn. Returns the innermost id. */
    private suspend fun folderFor(subfolder: String?): Step<String> {
        val segments = subfolder.orEmpty().split('/').map(String::trim).filter(String::isNotEmpty)
        var parent = ROOT_PARENT
        var path = ""
        for (name in listOf(ROOT_FOLDER) + segments) {
            path = if (path.isEmpty()) name else "$path/$name"
            // Looked up and made under one lock: uploads that start together (a batch) would otherwise each find nothing and each make
            // a folder of the same name. The second one finds the first's folder once the lock is free.
            val id = folderIds[path] ?: folderLock.withLock {
                folderIds[path] ?: when (val step = findOrCreateFolder(name, parent)) {
                    is Step.Ok -> step.value.also { folderIds[path] = it }
                    is Step.Stop -> return step
                }
            }
            parent = id
        }
        return Step.Ok(parent)
    }

    private suspend fun findOrCreateFolder(name: String, parent: String): Step<String> {
        val query = "mimeType='$FOLDER_MIME' and name='${quoted(name)}' and " +
            "'${quoted(parent)}' in parents and trashed=false"
        when (val found = firstMatch(query, "files(id)")) {
            is Step.Stop -> return found
            is Step.Ok -> found.value?.string("id")?.let { return Step.Ok(it) }
        }
        val metadata = buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            putJsonArray("parents") { add(JsonPrimitive(parent)) }
        }
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = UrlCodec.url("$apiBase/files", listOf("fields" to "id")),
                headers = authorized(token),
                body = HttpBody.bytes(JSON_TYPE, metadata.toString().toByteArray(Charsets.UTF_8)),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Step.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Step.Stop(UploadResult.Retry(DriveReasons.NETWORK))
            }

            is Exchange.Reply -> {
                val id = DriveJson.objectOf(exchange.reply).string("id")
                when {
                    !exchange.reply.isSuccess -> Step.Stop(failureFor(exchange.reply))
                    id == null -> Step.Stop(UploadResult.Retry(DriveReasons.BAD_REPLY))
                    else -> Step.Ok(id)
                }
            }
        }
    }

    /** The file in [folder] whose `os_hash` is [hash], as a result to return instead of uploading it again. */
    private suspend fun findByHash(folder: String, hash: String): Step<UploadResult.Stored?> {
        val query = "appProperties has { key='$HASH_PROPERTY' and value='${quoted(hash)}' } and " +
            "'${quoted(folder)}' in parents and trashed=false"
        return when (val found = firstMatch(query, "files(id,size)")) {
            is Step.Stop -> {
                found
            }

            is Step.Ok -> {
                val match: JsonObject? = found.value
                val id = match?.string("id")
                Step.Ok(
                    if (match == null || id == null) {
                        null
                    } else {
                        UploadResult.Stored(remoteId = id, remoteSize = match.long("size"))
                    },
                )
            }
        }
    }

    /**
     * Where [upload] goes in [folder]. Nothing of its name there: a new file. A file of the same name, which is not the same
     * content (the hash check ran first): the conflict policy decides.
     */
    private suspend fun placeFor(upload: DriveUpload, folder: String): Step<Place> {
        val taken = when (val found = namedFile(upload.name, folder)) {
            is Step.Stop -> return found
            is Step.Ok -> found.value
        } ?: return Step.Ok(Place.Create(upload.name))
        val id = taken.string("id") ?: return Step.Stop(UploadResult.Retry(DriveReasons.BAD_REPLY))
        return when (upload.conflict) {
            ConflictPolicy.KEEP_BOTH -> when (val free = freeName(upload.name, folder)) {
                is Step.Stop -> free
                is Step.Ok -> Step.Ok(Place.Create(free.value))
            }

            ConflictPolicy.REPLACE -> Step.Ok(Place.Replace(fileId = id, name = upload.name))

            ConflictPolicy.SKIP -> Step.Stop(UploadResult.Stored(remoteId = id, remoteSize = taken.long("size")))
        }
    }

    /**
     * The first "name (n).ext" in [folder] that no file has, from 2. After [MAX_COPIES] Drive's own duplicate name is kept.
     *
     * The copies that already exist are listed once, so the numbers are chosen from one listing. Each number the listing leaves free is
     * still checked by its exact name, because the listing's "contains" match is a prefix search and can miss a copy.
     */
    private suspend fun freeName(name: String, folder: String): Step<String> {
        val stem = name.substringBeforeLast('.', name).ifEmpty { name }
        val listed = when (val found = namesLike(stem, folder)) {
            is Step.Stop -> return found
            is Step.Ok -> found.value
        }
        for (copy in 2..MAX_COPIES) {
            val candidate = numbered(name, copy)
            if (candidate in listed) continue
            when (val found = namedFile(candidate, folder)) {
                is Step.Stop -> return found
                is Step.Ok -> if (found.value == null) return Step.Ok(candidate)
            }
        }
        return Step.Ok(name)
    }

    /** The names of the files in [folder] that contain [stem], read page by page (a folder's copies of one name are few). */
    private suspend fun namesLike(stem: String, folder: String): Step<Set<String>> {
        val query = "name contains '${quoted(stem)}' and '${quoted(folder)}' in parents and mimeType!='$FOLDER_MIME' and trashed=false"
        val names = mutableSetOf<String>()
        var pageToken: String? = null
        var pages = 0
        do {
            val exchange = send { token ->
                HttpCall(
                    method = "GET",
                    url = UrlCodec.url(
                        "$apiBase/files",
                        listOfNotNull(
                            "q" to query,
                            "spaces" to "drive",
                            "fields" to "nextPageToken,files(name)",
                            "pageSize" to PAGE_SIZE_NAMES.toString(),
                            pageToken?.let { "pageToken" to it },
                        ),
                    ),
                    headers = authorized(token),
                )
            }
            when (exchange) {
                is Exchange.Stop -> {
                    return Step.Stop(exchange.result)
                }

                is Exchange.Lost -> {
                    return Step.Stop(UploadResult.Retry(DriveReasons.NETWORK))
                }

                is Exchange.Reply -> {
                    if (!exchange.reply.isSuccess) return Step.Stop(failureFor(exchange.reply))
                    val json = DriveJson.objectOf(exchange.reply)
                    json.array("files")?.forEach { file -> (file as? JsonObject)?.string("name")?.let(names::add) }
                    pageToken = json.string("nextPageToken")
                }
            }
            pages++
        } while (pageToken != null && pages < MAX_LIST_PAGES)
        return Step.Ok(names)
    }

    /** The oldest file called exactly [name] in [folder], folders excluded, or null. */
    private suspend fun namedFile(name: String, folder: String): Step<JsonObject?> {
        val query = "name='${quoted(name)}' and '${quoted(folder)}' in parents and " +
            "mimeType!='$FOLDER_MIME' and trashed=false"
        return firstMatch(query, "files(id,size)")
    }

    /** The oldest file matching [query], or null when there is none. */
    private suspend fun firstMatch(query: String, fields: String): Step<JsonObject?> {
        val exchange = send { token ->
            HttpCall(
                method = "GET",
                url = UrlCodec.url(
                    "$apiBase/files",
                    listOf(
                        "q" to query,
                        "spaces" to "drive",
                        "fields" to fields,
                        "orderBy" to "createdTime",
                        "pageSize" to PAGE_SIZE.toString(),
                    ),
                ),
                headers = authorized(token),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> Step.Stop(exchange.result)

            is Exchange.Lost -> Step.Stop(UploadResult.Retry(DriveReasons.NETWORK))

            is Exchange.Reply -> if (exchange.reply.isSuccess) {
                Step.Ok(DriveJson.objectOf(exchange.reply).array("files")?.firstOrNull() as? JsonObject)
            } else {
                Step.Stop(failureFor(exchange.reply))
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Multipart: one request with the metadata and the bytes
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun multipart(upload: DriveUpload, place: Place, folder: String, total: Long): UploadResult {
        val boundary = "os_drive_" + PkceChallenge.randomToken(random, BOUNDARY_BYTES)
        val head = (
            "--$boundary\r\nContent-Type: $JSON_TYPE\r\n\r\n" + metadataFor(upload, place, folder) +
                "\r\n--$boundary\r\nContent-Type: ${upload.media.mimeType}\r\n\r\n"
        ).toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val media = upload.media.part(0, total)
        val body = HttpBody("multipart/related; boundary=$boundary", head.size + total + tail.size) { out ->
            out.write(head)
            media.write(out)
            out.write(tail)
        }
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = UrlCodec.url(place.endpoint(uploadBase), listOf("uploadType" to "multipart", "fields" to "id,size")),
                headers = authorized(token) + place.overrides(),
                body = body,
            )
        }
        return when (exchange) {
            is Exchange.Stop -> exchange.result

            // The file may have been created and only the reply lost; the next attempt's hash check finds it.
            is Exchange.Lost -> UploadResult.Retry(DriveReasons.NETWORK)

            is Exchange.Reply -> when {
                exchange.reply.isSuccess -> stored(exchange.reply)
                exchange.reply.code == HTTP_NOT_FOUND -> folderGone()
                else -> failureFor(exchange.reply)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Resumable: a session, then chunks, each acknowledged with the bytes Drive holds
    // ------------------------------------------------------------------------------------------------------------

    private suspend fun resumable(upload: DriveUpload, place: Place, folder: String, total: Long): UploadResult {
        val metadata = metadataFor(upload, place, folder).toByteArray(Charsets.UTF_8)
        val exchange = send { token ->
            HttpCall(
                method = "POST",
                url = UrlCodec.url(place.endpoint(uploadBase), listOf("uploadType" to "resumable", "fields" to "id,size")),
                headers = authorized(token) + place.overrides() + mapOf(
                    "X-Upload-Content-Type" to upload.media.mimeType,
                    "X-Upload-Content-Length" to total.toString(),
                ),
                body = HttpBody.bytes(JSON_TYPE, metadata),
            )
        }
        val reply = when (exchange) {
            is Exchange.Stop -> return exchange.result
            is Exchange.Lost -> return UploadResult.Retry(DriveReasons.NETWORK)
            is Exchange.Reply -> exchange.reply
        }
        if (reply.code == HTTP_NOT_FOUND) return folderGone()
        if (!reply.isSuccess) return failureFor(reply)
        val session = reply.header("Location") ?: return UploadResult.Retry(DriveReasons.BAD_REPLY)
        // The session address is where the document's bytes will go: only Drive's own upload host is accepted.
        if (!isTrustedSession(session)) return UploadResult.Failed(DriveReasons.BAD_REPLY)
        return transfer(session, upload, total, startOffset = 0).withSession(upload.contentHash)
    }

    /**
     * Sends the bytes of [upload] from [startOffset] to the end, one chunk per request.
     *
     * Drive answers a chunk with 308 and a `Range` of what it holds, which may be less than was sent; the next chunk
     * starts there. A dropped connection or a server error is followed by a status query and the transfer continues
     * from what Drive reports. After [maxTransferFailures] such failures, or a rate limit, the attempt ends with
     * [UploadResult.Partial] so the queue keeps the session and the next attempt resumes instead of starting again.
     */
    private suspend fun transfer(
        session: String,
        upload: DriveUpload,
        total: Long,
        startOffset: Long,
    ): UploadResult {
        var offset = startOffset
        var failures = 0
        var askStatus = false
        while (true) {
            if (askStatus) {
                when (val status = status(session, total)) {
                    is Status.Done -> {
                        return status.result
                    }

                    is Status.At -> {
                        offset = status.offset
                        askStatus = false
                    }

                    Status.Expired -> {
                        return UploadResult.Retry(DriveReasons.SESSION_EXPIRED)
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
                // Drive holds every byte but has not said the file exists: only a status query can tell.
                askStatus = true
                if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                backoff(failures)
                continue
            }

            val length = minOf(chunkBytes.toLong(), total - offset)
            val from = offset
            val exchange = send { token ->
                HttpCall(
                    method = "PUT",
                    url = session,
                    headers = authorized(token) + ("Content-Range" to "bytes $from-${from + length - 1}/$total"),
                    body = upload.media.part(from, length),
                )
            }
            when (exchange) {
                is Exchange.Stop -> {
                    return stopped(exchange.result, session, offset)
                }

                is Exchange.Lost -> {
                    askStatus = true
                    if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                    backoff(failures)
                }

                is Exchange.Reply -> {
                    val reply = exchange.reply
                    when {
                        reply.isSuccess -> {
                            return stored(reply)
                        }

                        reply.code == HTTP_RESUME_INCOMPLETE -> {
                            val held = heldBytes(reply)
                            if (held <= offset) {
                                if (++failures > maxTransferFailures) return UploadResult.Partial(session, held)
                                backoff(failures)
                            }
                            offset = held
                            upload.onProgress(offset)
                        }

                        reply.code == HTTP_NOT_FOUND || reply.code == HTTP_GONE -> {
                            return UploadResult.Retry(DriveReasons.SESSION_EXPIRED)
                        }

                        reply.code >= HTTP_SERVER_ERROR -> {
                            // A service that named a wait is not asked again now: the attempt ends and the queue waits for it.
                            DriveJson.retryAfterMillis(reply)?.let { wait ->
                                return UploadResult.Partial(session, offset, afterMillis = wait)
                            }
                            askStatus = true
                            if (++failures > maxTransferFailures) return UploadResult.Partial(session, offset)
                            backoff(failures)
                        }

                        else -> {
                            return stopped(failureFor(reply), session, offset)
                        }
                    }
                }
            }
        }
    }

    /** Asks [session] how many bytes it holds (`Content-Range: bytes * /total`, an empty PUT). */
    private suspend fun status(session: String, total: Long): Status {
        val exchange = send { token ->
            HttpCall(
                method = "PUT",
                url = session,
                headers = authorized(token) + ("Content-Range" to "bytes */$total"),
                body = HttpBody.bytes(OCTET_STREAM, ByteArray(0)),
            )
        }
        return when (exchange) {
            is Exchange.Stop -> {
                Status.Stop(exchange.result)
            }

            is Exchange.Lost -> {
                Status.Lost
            }

            is Exchange.Reply -> {
                val reply = exchange.reply
                when {
                    reply.isSuccess -> Status.Done(stored(reply))
                    reply.code == HTTP_RESUME_INCOMPLETE -> Status.At(heldBytes(reply))
                    reply.code == HTTP_NOT_FOUND || reply.code == HTTP_GONE -> Status.Expired
                    reply.code >= HTTP_SERVER_ERROR -> Status.Lost
                    else -> Status.Stop(failureFor(reply))
                }
            }
        }
    }

    /** One past the last byte in a 308's `Range: bytes=0-N`, or zero when Drive holds nothing yet (no header). */
    private fun heldBytes(reply: HttpReply): Long {
        val range = reply.header("Range")?.trim() ?: return 0
        val end = range.removePrefix("bytes=").substringAfter('-', missingDelimiterValue = "").toLongOrNull()
        return if (end == null || end < 0) 0 else end + 1
    }

    /**
     * A stop in the middle of a transfer keeps the session when trying again later can still finish it. The service's wait
     * (`Retry-After` on a rate limit or outage) travels with it, so the next attempt does not start before the service asked.
     */
    private fun stopped(result: UploadResult, session: String, offset: Long): UploadResult =
        if (result is UploadResult.Retry) UploadResult.Partial(session, offset, afterMillis = result.afterMillis) else result

    // ------------------------------------------------------------------------------------------------------------
    // Requests and replies
    // ------------------------------------------------------------------------------------------------------------

    /**
     * Sends the call [build] makes with the current access token. A 401 refreshes the token and tries once more; a
     * second 401 means the sign-in no longer works.
     */
    private suspend fun send(build: (accessToken: String) -> HttpCall): Exchange {
        var forceRefresh = false
        var rejected: String? = null
        for (attempt in 1..2) {
            val token = when (val granted = tokens.accessToken(forceRefresh, rejected)) {
                is AccessToken.Granted -> granted.value
                is AccessToken.Refused -> return Exchange.Stop(granted.result)
            }
            when (val result = http.send(EgressPurpose.DESTINATION_UPLOAD, build(token))) {
                is EgressResult.Blocked -> return Exchange.Stop(UploadResult.Failed(DriveReasons.EGRESS_BLOCKED))
                is EgressResult.Failed -> return Exchange.Lost(result.cause)
                is EgressResult.Sent -> if (result.value.code != HTTP_UNAUTHORIZED) return Exchange.Reply(result.value)
            }
            forceRefresh = true
            rejected = token
        }
        return Exchange.Stop(UploadResult.NeedsSignIn)
    }

    /** What a refusal means for the queue (the brief's error table, from Drive's documented reasons). */
    private fun failureFor(reply: HttpReply): UploadResult = when {
        reply.code == HTTP_FORBIDDEN -> {
            val reasons = DriveJson.errorReasons(reply)
            when {
                reasons.any { it in STORAGE_REASONS } -> {
                    UploadResult.Failed(DriveReasons.STORAGE_FULL)
                }

                reasons.any { it in RATE_REASONS } -> {
                    UploadResult.Retry(DriveReasons.RATE_LIMITED, DriveJson.retryAfterMillis(reply))
                }

                reasons.any { it in PERMISSION_REASONS } -> {
                    UploadResult.NeedsSignIn
                }

                else -> {
                    UploadResult.Failed(DriveReasons.REFUSED)
                }
            }
        }

        reply.code == HTTP_TOO_MANY_REQUESTS -> {
            UploadResult.Retry(DriveReasons.RATE_LIMITED, DriveJson.retryAfterMillis(reply))
        }

        reply.code >= HTTP_SERVER_ERROR -> {
            UploadResult.Retry(DriveReasons.UNAVAILABLE, DriveJson.retryAfterMillis(reply))
        }

        else -> {
            UploadResult.Failed(DriveReasons.REFUSED)
        }
    }

    private fun stored(reply: HttpReply): UploadResult {
        val json = DriveJson.objectOf(reply)
        val id = json.string("id") ?: return UploadResult.Retry(DriveReasons.BAD_REPLY)
        return UploadResult.Stored(remoteId = id, remoteSize = json.long("size"))
    }

    /**
     * The cached folder was deleted in Drive: forget every cached id, and let the next attempt find or create them
     * again.
     */
    private fun folderGone(): UploadResult {
        folderIds.clear()
        return UploadResult.Retry(DriveReasons.FOLDER_GONE)
    }

    /**
     * The metadata sent with the media. A new file names its folder as its parent; an update of an existing file must not,
     * because Drive refuses `parents` on an update, so it carries only the name, the type and the hash.
     */
    private fun metadataFor(upload: DriveUpload, place: Place, folder: String): String = buildJsonObject {
        put("name", place.name)
        put("mimeType", upload.convertTo ?: upload.media.mimeType)
        if (place is Place.Create) putJsonArray("parents") { add(JsonPrimitive(folder)) }
        putJsonObject("appProperties") { put(HASH_PROPERTY, upload.contentHash) }
    }.toString()

    private fun authorized(token: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

    private fun isTrustedSession(session: String): Boolean = session.startsWith("$uploadBase/")

    /**
     * A new file is created with POST. An update of an existing file is a PATCH of that file (D5, REPLACE), sent as a POST with
     * `X-HTTP-Method-Override: PATCH`: HttpURLConnection, which [EgressHttp] uses, refuses PATCH as a method, and Google's APIs
     * honour the override header for a client that cannot send it.
     */
    private fun Place.overrides(): Map<String, String> = when (this) {
        is Place.Create -> emptyMap()
        is Place.Replace -> mapOf(METHOD_OVERRIDE_HEADER to "PATCH")
    }

    private fun Place.endpoint(base: String): String = when (this) {
        is Place.Create -> "$base/files"
        is Place.Replace -> "$base/files/${this.fileId}"
    }

    private sealed interface Exchange {
        class Reply(val reply: HttpReply) : Exchange

        class Lost(val cause: Throwable) : Exchange

        class Stop(val result: UploadResult) : Exchange
    }

    private sealed interface Step<out T> {
        class Ok<T>(val value: T) : Step<T>

        class Stop(val result: UploadResult) : Step<Nothing>
    }

    /** Where an upload lands: a new file in the folder, or over the existing file [fileId]. */
    private sealed interface Place {
        val name: String

        class Create(override val name: String) : Place

        class Replace(val fileId: String, override val name: String) : Place
    }

    private sealed interface Status {
        class Done(val result: UploadResult) : Status

        class At(val offset: Long) : Status

        class Stop(val result: UploadResult) : Status

        data object Expired : Status

        data object Lost : Status
    }

    companion object {
        /** Drive takes resumable chunks in multiples of this. */
        const val CHUNK_GRANULE = 256 * 1024

        const val DEFAULT_CHUNK_BYTES = 32 * CHUNK_GRANULE

        /** The largest file sent in one multipart request; anything larger is resumable. */
        const val MULTIPART_MAX_BYTES = 5L * 1024 * 1024

        /** Dropped chunks or status queries one attempt survives before handing the session back to the queue. */
        const val MAX_TRANSFER_FAILURES = 3

        /** How many "(n)" copies a KEEP_BOTH upload tries before it keeps Drive's own duplicate name. */
        const val MAX_COPIES = 99

        /** The first wait inside an attempt, doubled after each failure up to [RETRY_CAP_MILLIS]. */
        const val RETRY_BASE_MILLIS = 1_000L
        const val RETRY_CAP_MILLIS = 16_000L
        private const val MAX_BACKOFF_SHIFT = 10

        /** Separates a session token's content hash from the session's address. Neither can contain it. */
        private const val SESSION_SEPARATOR = "|"

        /** Pages of a copy listing read at most; a folder with more copies of one name than this keeps the exact checks. */
        private const val MAX_LIST_PAGES = 20
        private const val PAGE_SIZE_NAMES = 100

        /** One lock for every folder lookup: the folders are few, and a lookup is one request. */
        private val folderLock = Mutex()

        const val ROOT_FOLDER = "OpenScanner"
        const val HASH_PROPERTY = "os_hash"
        const val METHOD_OVERRIDE_HEADER = "X-HTTP-Method-Override"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"

        private const val ROOT_PARENT = "root"
        private const val JSON_TYPE = "application/json; charset=UTF-8"
        private const val OCTET_STREAM = "application/octet-stream"
        private const val PAGE_SIZE = 10
        private const val BOUNDARY_BYTES = 18

        private const val HTTP_RESUME_INCOMPLETE = 308
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_GONE = 410
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVER_ERROR = 500

        private val STORAGE_REASONS = setOf("storageQuotaExceeded", "teamDriveFileLimitExceeded")
        private val RATE_REASONS = setOf(
            "userRateLimitExceeded",
            "rateLimitExceeded",
            "dailyLimitExceeded",
            "quotaExceeded",
            "sharingRateLimitExceeded",
            "RATE_LIMIT_EXCEEDED",
        )
        // Sign-in reasons only. insufficientFilePermissions is about one file the account may not change: that file is refused, and the
        // other Drive jobs keep going (a file-level 403 must not stop every Drive send until the person signs in again).
        private val PERMISSION_REASONS = setOf(
            "insufficientPermissions",
            "ACCESS_TOKEN_SCOPE_INSUFFICIENT",
            "authError",
        )

        /** Drive's query language quotes with `'` and escapes with `\`. */
        internal fun quoted(value: String): String = value.replace("\\", "\\\\").replace("'", "\\'")

        /**
         * "Scan.pdf" as "Scan (2).pdf": the copy number goes before the extension, as a person names a copy. A name with no
         * extension, or a dot-file such as ".hidden", gets the number at its end.
         */
        internal fun numbered(name: String, copy: Int): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) {
                "${name.substring(0, dot)} ($copy)${name.substring(dot)}"
            } else {
                "$name ($copy)"
            }
        }
    }
}

/**
 * What an upload sends as its body: the bytes of a file on the device, or bytes a destination made for the upload (a Google
 * Doc's HTML, a Sheet's CSV). [part] is a range of them, which a resumable upload sends one chunk at a time.
 */
internal class Media private constructor(
    val mimeType: String,
    val length: Long,
    private val slice: (offset: Long, count: Long) -> HttpBody,
) {
    fun part(offset: Long, count: Long): HttpBody = slice(offset, count)

    companion object {
        fun file(mimeType: String, file: File): Media {
            val length = file.length()
            return Media(mimeType, length) { offset, count -> HttpBody.fileRange(mimeType, file, offset, count) }
        }

        fun bytes(mimeType: String, bytes: ByteArray): Media =
            Media(mimeType, bytes.size.toLong()) { offset, count ->
                HttpBody.bytes(mimeType, bytes.copyOfRange(offset.toInt(), (offset + count).toInt()))
            }
    }
}

/**
 * One thing to write to Drive: its name, its folder, its content and its hash, and what to do when its name is taken.
 *
 * [convertTo] is a Google type (`application/vnd.google-apps.document`, say) that Drive converts [media] into on arrival, or
 * null to keep the media's own type.
 */
internal class DriveUpload(
    val name: String,
    val subfolder: String?,
    val contentHash: String,
    val media: Media,
    val conflict: ConflictPolicy,
    val convertTo: String? = null,
    val onProgress: suspend (sentBytes: Long) -> Unit = {},
)
