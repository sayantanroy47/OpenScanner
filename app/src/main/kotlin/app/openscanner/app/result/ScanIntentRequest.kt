// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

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
    /** A URI the caller owns and may have granted write access to, or null when the result is shared instead. */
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
        fun from(intent: Intent?): ScanIntentRequest? {
            intent ?: return null
            return when (intent.action) {
                ScanIntents.ACTION_SCAN -> ScanIntentRequest(
                    kind = Kind.SCAN,
                    mode = intent.getStringExtra(ScanIntents.EXTRA_MODE)?.takeIf(::isPlainId),
                    format = ScanFormat.fromId(intent.getStringExtra(ScanIntents.EXTRA_FORMAT)),
                    maxBytes = capOf(intent.getLongExtra(ScanIntents.EXTRA_MAX_BYTES, 0L)),
                    keepCopy = intent.getBooleanExtra(ScanIntents.EXTRA_KEEP_COPY, false),
                    output = outputOf(intent),
                )

                MediaStore.ACTION_IMAGE_CAPTURE -> ScanIntentRequest(
                    kind = Kind.IMAGE_CAPTURE,
                    mode = null,
                    format = ScanFormat.IMAGE,
                    maxBytes = null,
                    keepCopy = false,
                    output = outputOf(intent),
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

        @Suppress("DEPRECATION")
        private fun outputOf(intent: Intent): Uri? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java)
            } else {
                intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT)
            }

        private const val MAX_ID = 24
    }
}
