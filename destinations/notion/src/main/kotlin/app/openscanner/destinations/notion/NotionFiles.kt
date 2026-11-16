// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.HttpBody
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.SecureRandom

/**
 * Sends a file to Notion's File Upload API and returns the upload's id, ready to attach to a block (FR-SND-014).
 *
 * A file up to 20 MB goes in one request: create the upload, then send its bytes. A larger one is created as a multi-part upload,
 * sent in [NotionClient.PART_BYTES] parts with a `part_number` each, and completed. An upload that is not attached within an hour
 * expires on Notion's side, so the caller attaches it straight away.
 */
internal class NotionFiles(
    private val client: NotionClient,
    private val random: SecureRandom = SecureRandom(),
) {
    suspend fun upload(token: String, file: File, displayName: String, mimeType: String): Outcome<String> {
        val size = file.length()
        return if (size <= NotionClient.SINGLE_PART_MAX_BYTES) {
            single(token, file, displayName, mimeType, size)
        } else {
            multiPart(token, file, displayName, mimeType, size)
        }
    }

    private suspend fun single(token: String, file: File, name: String, mime: String, size: Long): Outcome<String> {
        val created = client.step(
            EgressPurpose.DESTINATION_UPLOAD,
            token,
            "POST",
            "/file_uploads",
            json = buildJsonObject {
                put("filename", name)
                put("content_type", mime)
            },
        )
        val id = when (created) {
            is Outcome.Value -> created.value.string("id") ?: return Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY))
            is Outcome.Stop -> return Outcome.Stop(created.result)
        }
        val sent = settle<JsonObject>(
            client.send(
                EgressPurpose.DESTINATION_UPLOAD,
                token,
                "POST",
                "/file_uploads/$id/send",
                body = fileBody(name, mime, file, 0, size, partNumber = null),
            ),
        ) { reply -> if (reply.isSuccess) Outcome.Value(objectOf(reply)) else Outcome.Stop(failureFor(reply)) }
        return uploaded(sent, id)
    }

    private suspend fun multiPart(token: String, file: File, name: String, mime: String, size: Long): Outcome<String> {
        val parts = ((size + NotionClient.PART_BYTES - 1) / NotionClient.PART_BYTES).toInt()
        val created = client.step(
            EgressPurpose.DESTINATION_UPLOAD,
            token,
            "POST",
            "/file_uploads",
            json = buildJsonObject {
                put("mode", "multi_part")
                put("number_of_parts", parts)
                put("filename", name)
                put("content_type", mime)
            },
        )
        val id = when (created) {
            is Outcome.Value -> created.value.string("id") ?: return Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY))
            is Outcome.Stop -> return Outcome.Stop(created.result)
        }
        for (number in 1..parts) {
            val offset = (number - 1) * NotionClient.PART_BYTES
            val length = minOf(NotionClient.PART_BYTES, size - offset)
            val part = settle<Unit>(
                client.send(
                    EgressPurpose.DESTINATION_UPLOAD,
                    token,
                    "POST",
                    "/file_uploads/$id/send",
                    body = fileBody(name, mime, file, offset, length, partNumber = number),
                ),
            ) { reply -> if (reply.isSuccess) Outcome.Value(Unit) else Outcome.Stop(failureFor(reply)) }
            if (part is Outcome.Stop) return Outcome.Stop(part.result)
        }
        val done = client.step(EgressPurpose.DESTINATION_UPLOAD, token, "POST", "/file_uploads/$id/complete")
        return when (done) {
            is Outcome.Value -> if (done.value.string("status") ==
                STATUS_UPLOADED
            )
                Outcome.Value(id)
            else
                Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY))

            is Outcome.Stop -> Outcome.Stop(done.result)
        }
    }

    /** The upload is usable once Notion reports it `uploaded`; any other status means the send is not done. */
    private fun uploaded(sent: Outcome<JsonObject>, id: String): Outcome<String> = when (sent) {
        is Outcome.Stop -> Outcome.Stop(sent.result)

        is Outcome.Value -> if (sent.value.string("status") ==
            STATUS_UPLOADED
        )
            Outcome.Value(id)
        else
            Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY))
    }

    /**
     * The multipart body of one send: an optional `part_number` field, then the bytes of [file] from [offset] as the `file` part. The
     * length is declared up front, so the connection streams it and never holds a whole document in memory.
     */
    private fun fileBody(name: String, mime: String, file: File, offset: Long, length: Long, partNumber: Int?): HttpBody {
        val boundary = "os_notion_" + randomHex(random)
        val head = buildString {
            if (partNumber != null) {
                append("--").append(boundary).append("\r\n")
                append("Content-Disposition: form-data; name=\"part_number\"\r\n\r\n")
                append(partNumber).append("\r\n")
            }
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"").append(quoted(name)).append("\"\r\n")
            append("Content-Type: ").append(mime).append("\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val media = HttpBody.fileRange(mime, file, offset, length)
        return HttpBody("multipart/form-data; boundary=$boundary", head.size + length + tail.size) { out ->
            out.write(head)
            media.write(out)
            out.write(tail)
        }
    }

    private fun quoted(name: String): String = name.replace("\"", "_").replace("\\", "_").replace("\r", "_").replace("\n", "_")

    private companion object {
        const val STATUS_UPLOADED = "uploaded"

        fun randomHex(random: SecureRandom): String {
            val bytes = ByteArray(BOUNDARY_BYTES)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        const val BOUNDARY_BYTES = 12
    }
}
