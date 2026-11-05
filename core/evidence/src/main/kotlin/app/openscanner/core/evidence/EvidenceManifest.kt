// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * What an evidence capture says about itself (M1 1.23-02, FR-SEC-005): the document, the app and phone that made it, when and
 * where, and a hash of every page's original. `docs/evidence-format.md` is the specification; this is the same thing in code.
 */
@Serializable
data class EvidenceManifest(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val documentId: String,
    /** When the manifest was made, UTC, ISO 8601 with a trailing `Z`. */
    val createdAt: String,
    val app: AppInfo,
    val device: DeviceInfo,
    /** Where the phone was when the first page was taken, or null when the person did not allow it or none was available. */
    val location: LocationInfo?,
    /** True when the pages' renders carry a visible stamp of the time and place. */
    val stamp: Boolean,
    val pages: List<PageEntry>,
) {
    @Serializable
    data class AppInfo(val name: String, val version: String, val versionCode: Long)

    @Serializable
    data class DeviceInfo(val manufacturer: String, val model: String, val sdk: Int)

    @Serializable
    data class LocationInfo(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float,
        /** The fix's own time, UTC, ISO 8601. */
        val time: String,
    )

    @Serializable
    data class PageEntry(
        val index: Int,
        /** The path of the page's original inside an evidence export, such as `pages/page-001.jpg`. */
        val file: String,
        val sha256: String,
        val bytes: Long,
        /** SHA-256 of the page's edit recipe when the manifest was signed. */
        val recipeSha256: String,
        val capturedAt: String,
        /** True when [capturedAt] is the file's time, because the page was made before the capture time was kept (A8-010). */
        val timeFromFile: Boolean = false,
    )

    companion object {
        const val FORMAT = "openscanner-evidence"
        const val VERSION = 1

        /** The name a page's original has in an export: `pages/page-001.jpg` for the first. */
        fun pageFile(index: Int): String = "pages/page-${(index + 1).toString().padStart(3, '0')}.jpg"
    }
}

/** What a page contributes to a manifest: where its original is, and what is known about it. */
class EvidencePageInput(
    val index: Int,
    val original: File,
    val recipeSha256: String,
    val capturedAt: String,
    /** See [EvidenceManifest.PageEntry.timeFromFile]. */
    val timeFromFile: Boolean = false,
)

/** Making a manifest, and writing and reading its bytes. */
object EvidenceManifests {
    private val reader = Json { ignoreUnknownKeys = true }

    /** The manifest of a capture: hashes every page's original as it is on disk right now. */
    fun build(
        documentId: String,
        createdAt: String,
        app: EvidenceManifest.AppInfo,
        device: EvidenceManifest.DeviceInfo,
        location: EvidenceManifest.LocationInfo?,
        stamp: Boolean,
        pages: List<EvidencePageInput>,
    ): EvidenceManifest = EvidenceManifest(
        documentId = documentId,
        createdAt = createdAt,
        app = app,
        device = device,
        // A position with a number that is not finite would be written as NaN, which is not JSON: the record would not read back.
        location = location?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() && it.accuracyMeters.isFinite() },
        stamp = stamp,
        pages = pages.map { page ->
            EvidenceManifest.PageEntry(
                index = page.index,
                file = EvidenceManifest.pageFile(page.index),
                sha256 = sha256Hex(page.original),
                bytes = page.original.length(),
                recipeSha256 = page.recipeSha256,
                capturedAt = page.capturedAt,
                timeFromFile = page.timeFromFile,
            )
        },
    )

    /**
     * The manifest as the bytes that are signed: keys in the order the specification lists them, no white space, UTF-8, no byte
     * order mark. Written by hand rather than by a serialiser so that the layout is the specification's and not an accident of a
     * library version: a third-party verifier hashes the file and never re-serialises, but a person reading the specification
     * should find the same shape in the file.
     */
    fun bytes(manifest: EvidenceManifest): ByteArray {
        val out = StringBuilder(MIN_CAPACITY)
        out.append('{')
        out.append("\"format\":").append(string(manifest.format))
        out.append(",\"version\":").append(manifest.version)
        out.append(",\"documentId\":").append(string(manifest.documentId))
        out.append(",\"createdAt\":").append(string(manifest.createdAt))
        out.append(",\"app\":{\"name\":").append(string(manifest.app.name))
        out.append(",\"version\":").append(string(manifest.app.version))
        out.append(",\"versionCode\":").append(manifest.app.versionCode).append('}')
        out.append(",\"device\":{\"manufacturer\":").append(string(manifest.device.manufacturer))
        out.append(",\"model\":").append(string(manifest.device.model))
        out.append(",\"sdk\":").append(manifest.device.sdk).append('}')
        out.append(",\"location\":")
        val location = manifest.location
        if (location == null) {
            out.append("null")
        } else {
            out.append("{\"latitude\":").append(location.latitude)
            out.append(",\"longitude\":").append(location.longitude)
            out.append(",\"accuracyMeters\":").append(location.accuracyMeters)
            out.append(",\"time\":").append(string(location.time)).append('}')
        }
        out.append(",\"stamp\":").append(manifest.stamp)
        out.append(",\"pages\":[")
        manifest.pages.forEachIndexed { i, page ->
            if (i > 0) out.append(',')
            out.append("{\"index\":").append(page.index)
            out.append(",\"file\":").append(string(page.file))
            out.append(",\"sha256\":").append(string(page.sha256))
            out.append(",\"bytes\":").append(page.bytes)
            out.append(",\"recipeSha256\":").append(string(page.recipeSha256))
            out.append(",\"capturedAt\":").append(string(page.capturedAt))
            // Written only when true, so a page with a known capture time is the same bytes as before (A8-010).
            if (page.timeFromFile) out.append(",\"timeFromFile\":true")
            out.append('}')
        }
        out.append("]}")
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** The manifest in [bytes], or null when they are not one this build can read. Unknown keys are ignored. */
    fun read(bytes: ByteArray): EvidenceManifest? =
        runCatching {
            reader.decodeFromString(EvidenceManifest.serializer(), String(bytes, Charsets.UTF_8))
        }.getOrNull()

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return hex(digest.digest())
    }

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** A JSON string literal (RFC 8259): quotes and backslashes escaped, control characters as `\u00XX`, the rest as it is. */
    private fun string(value: String): String = buildString {
        append('"')
        for (c in value) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u").append("%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }

    private const val MIN_CAPACITY = 512
    private const val BUFFER = 64 * 1024
}
