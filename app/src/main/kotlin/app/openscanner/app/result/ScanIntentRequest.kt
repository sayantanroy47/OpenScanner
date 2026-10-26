// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.openscanner.feature.camera.contract.ScanFormat
import app.openscanner.feature.camera.contract.ScanIntents

/**
 * What a caller asked the scanner for (M1 1.13-05).
 *
 * Built from an intent that came from **another app**, so every field is treated as untrusted: a mode is accepted only as a
 * short plain identifier (and the camera ignores one it does not know), a size cap below a sensible floor is no cap, and an
 * intent this activity does not answer to yields null rather than a guess.
 */
data class ScanIntentRequest(
    val kind: Kind,
    val mode: String?,
    val format: ScanFormat,
    val maxBytes: Long?,
    val keepCopy: Boolean,
    /**
     * A `content://` URI the caller owns and may have granted write access to, or null when the result is shared instead.
     * A `file://` URI, or one on this app's own providers, is never kept here: see [outputOf].
     */
    val output: Uri?,
) {
    /** Which door the caller came through; the answer is shaped by it. */
    enum class Kind {
        /** `app.openscanner.action.SCAN`: the full contract. */
        SCAN,

        /** `ACTION_IMAGE_CAPTURE`: the platform camera contract; a picture, to `EXTRA_OUTPUT` or as a thumbnail. */
        IMAGE_CAPTURE,

        /** `GET_CONTENT` or `OPEN_DOCUMENT`: "pick a file", answered by scanning one. */
        PICK,
    }

    companion object {
        /**
         * @param ownAuthorities the content authorities of this app's own providers, which a caller's output must never name:
         * a write there would overwrite files the app serves itself.
         */
        fun from(intent: Intent?, ownAuthorities: Set<String> = emptySet()): ScanIntentRequest? {
            intent ?: return null
            return when (intent.action) {
                ScanIntents.ACTION_SCAN -> ScanIntentRequest(
                    kind = Kind.SCAN,
                    mode = intent.getStringExtra(ScanIntents.EXTRA_MODE)?.takeIf(::isPlainId),
                    format = ScanFormat.fromId(intent.getStringExtra(ScanIntents.EXTRA_FORMAT)),
                    maxBytes = capOf(intent.getLongExtra(ScanIntents.EXTRA_MAX_BYTES, 0L)),
                    keepCopy = intent.getBooleanExtra(ScanIntents.EXTRA_KEEP_COPY, false),
                    output = outputOf(intent, ownAuthorities),
                )

                MediaStore.ACTION_IMAGE_CAPTURE -> ScanIntentRequest(
                    kind = Kind.IMAGE_CAPTURE,
                    mode = null,
                    format = ScanFormat.IMAGE,
                    maxBytes = null,
                    keepCopy = false,
                    output = outputOf(intent, ownAuthorities),
                )

                Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT -> pick(intent)

                else -> null
            }
        }

        /** A picker request is answered only when the caller can open the result and asked for something a scan can be. */
        private fun pick(intent: Intent): ScanIntentRequest? {
            if (!intent.hasCategory(Intent.CATEGORY_OPENABLE)) return null
            val type = intent.type
            val format = when {
                type == null || type == "*/*" || type == "application/pdf" -> ScanFormat.PDF
                type.startsWith("image/") -> ScanFormat.IMAGE
                else -> return null
            }
            return ScanIntentRequest(Kind.PICK, null, format, null, keepCopy = false, output = null)
        }

        private fun isPlainId(value: String) =
            value.length in 1..MAX_ID && value.all { it.isLetterOrDigit() || it == '_' }

        private fun capOf(bytes: Long): Long? = bytes.takeIf { it >= ScanIntents.MIN_MAX_BYTES }

        /**
         * The caller's named output, kept only when it is a `content://` URI on another app's provider. A `file://` URI names a
         * path this app cannot vouch for, and an authority of this app's own would let the caller overwrite the app's files, so
         * both count as no output: the caller gets the shared answer instead of a write to a place it did not safely choose.
         */
        @Suppress("DEPRECATION")
        private fun outputOf(intent: Intent, ownAuthorities: Set<String>): Uri? {
            val raw: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java)
            } else {
                intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT)
            }
            if (raw == null || raw.scheme != ContentResolver.SCHEME_CONTENT) return null
            val authority = raw.authority ?: return null
            return raw.takeUnless { authority in ownAuthorities }
        }

        private const val MAX_ID = 24
    }
}
