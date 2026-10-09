// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

/**
 * Asking OpenScanner to scan something and hand the result back (M1 1.13-05, 1.13-06; the full description is
 * `docs/integrations/scan-intent.md`).
 *
 * This is the contract another app, or another module of this one, uses: `registerForActivityResult(ScanContract())` and
 * `launch(ScanRequest(...))`. The result is a `content://` URI the caller may read, or the file the caller named in
 * [ScanRequest.output]. The contract is deliberately small and self-contained - it names only the intent's action, its extras and
 * its result - so another app can copy this file instead of depending on this module.
 */
class ScanContract(
    /** The app to ask; only a build that carries a different application id (a debug build) names another. */
    private val targetPackage: String = ScanIntents.PACKAGE,
) : ActivityResultContract<ScanRequest, ScanResult>() {
    override fun createIntent(context: Context, input: ScanRequest): Intent = Intent(ScanIntents.ACTION_SCAN).apply {
        // An explicit package: the caller means OpenScanner, and an implicit intent could be answered by a lookalike.
        setPackage(targetPackage)
        input.mode?.let { putExtra(ScanIntents.EXTRA_MODE, it) }
        putExtra(ScanIntents.EXTRA_FORMAT, input.format.id)
        input.maxBytes?.let { putExtra(ScanIntents.EXTRA_MAX_BYTES, it) }
        putExtra(ScanIntents.EXTRA_KEEP_COPY, input.keepCopy)
        input.output?.let {
            putExtra(ScanIntents.EXTRA_OUTPUT, it)
            clipData = android.content.ClipData.newRawUri("output", it)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): ScanResult {
        if (resultCode != android.app.Activity.RESULT_OK) return ScanResult.Cancelled
        val uri =
            intent?.data ?: return ScanResult.Failed(intent?.getStringExtra(ScanIntents.EXTRA_ERROR) ?: "no_result")
        return ScanResult.Success(
            uri = uri,
            mimeType = intent.type ?: intent.getStringExtra(ScanIntents.EXTRA_MIME_TYPE),
            pages = intent.getIntExtra(ScanIntents.EXTRA_PAGES, 0),
            sizeBytes = intent.getLongExtra(ScanIntents.EXTRA_SIZE_BYTES, -1L).takeIf { it >= 0 },
            documentId = intent.getStringExtra(ScanIntents.EXTRA_DOCUMENT),
        )
    }
}

/** What the caller wants scanned, and how the result should come back. */
data class ScanRequest(
    /** A capture mode id (`document`, `idcard`, `book`, `whiteboard`, `receipt`, `barcode`), or null for the default. */
    val mode: String? = null,
    val format: ScanFormat = ScanFormat.PDF,
    /** A size the result must fit under, in bytes; OpenScanner lowers quality and resolution to meet it. Null for none. */
    val maxBytes: Long? = null,
    /** True to also keep the scan in the person's library; false (the default) leaves nothing behind. */
    val keepCopy: Boolean = false,
    /** A URI the caller owns and has granted write access to; the result is written there instead of being shared. */
    val output: Uri? = null,
)

/** What a scan comes back as. */
enum class ScanFormat(val id: String) {
    /** All the pages as one PDF. */
    PDF("pdf"),

    /** The first page as one JPEG picture. */
    IMAGE("image"),
    ;

    companion object {
        fun fromId(id: String?): ScanFormat = entries.firstOrNull { it.id == id } ?: PDF
    }
}

/** How a request ended. */
sealed interface ScanResult {
    /** [uri] can be read by the caller (a grant came with it, or it is the caller's own [ScanRequest.output]). */
    data class Success(
        val uri: Uri,
        val mimeType: String?,
        val pages: Int,
        val sizeBytes: Long?,
        /** The library document, only when [ScanRequest.keepCopy] was set. */
        val documentId: String?,
    ) : ScanResult

    /** The person closed the scanner without sending anything. */
    data object Cancelled : ScanResult

    /** The scan could not be delivered; [reason] is a short machine-readable key. */
    data class Failed(val reason: String) : ScanResult
}

/** The names of the intent a caller sends and the extras it carries. */
object ScanIntents {
    const val PACKAGE = "app.openscanner"

    /** The action OpenScanner's own contract uses; `ACTION_IMAGE_CAPTURE` and `GET_CONTENT` are answered too. */
    const val ACTION_SCAN = "app.openscanner.action.SCAN"

    const val EXTRA_MODE = "app.openscanner.extra.MODE"
    const val EXTRA_FORMAT = "app.openscanner.extra.FORMAT"
    const val EXTRA_MAX_BYTES = "app.openscanner.extra.MAX_BYTES"
    const val EXTRA_KEEP_COPY = "app.openscanner.extra.KEEP_COPY"

    /** The caller's output URI; the same extra name as `MediaStore.EXTRA_OUTPUT`, so a caller of either contract uses one. */
    const val EXTRA_OUTPUT = "output"

    // In the result:
    const val EXTRA_PAGES = "app.openscanner.extra.PAGES"
    const val EXTRA_SIZE_BYTES = "app.openscanner.extra.SIZE_BYTES"
    const val EXTRA_MIME_TYPE = "app.openscanner.extra.MIME_TYPE"
    const val EXTRA_DOCUMENT = "app.openscanner.extra.DOCUMENT"
    const val EXTRA_ERROR = "app.openscanner.extra.ERROR"

    /** The smallest size cap honoured: below this a page is not a page, and a request for it is treated as no cap. */
    const val MIN_MAX_BYTES = 20_000L
}
