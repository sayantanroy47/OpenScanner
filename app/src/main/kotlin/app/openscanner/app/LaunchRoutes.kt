// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.SendingLaunch
import app.openscanner.core.navigation.SendingRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What an intent from outside the app asks to open (M1 1.12-05, 1.13-01, 1.13-03).
 *
 * One place decides it, so a shortcut, the Quick Settings tile, the home-screen icon and the share target all arrive the same
 * way and a new entry point is a new `action` here and a new row in a manifest, not new code in the activity.
 */
object LaunchRoutes {
    /** Open the camera, optionally in a mode ([EXTRA_MODE]) or on an existing document ([EXTRA_DOCUMENT]). */
    const val ACTION_SCAN = "app.openscanner.action.SCAN"

    /** Open the progress of an import that is already running ([EXTRA_WORK_ID]). */
    const val ACTION_IMPORT_PROGRESS = "app.openscanner.action.IMPORT_PROGRESS"

    /**
     * Open the import on a shared batch some of which is already in the library ([EXTRA_HELD_BATCH]), so the person chooses what to
     * do with the repeats (X7-012).
     */
    const val ACTION_IMPORT_HELD = "app.openscanner.action.IMPORT_HELD"

    /** Open a document ([EXTRA_DOCUMENT]); what a tap on the recent-documents widget sends. */
    const val ACTION_OPEN = "app.openscanner.action.OPEN"

    /** The type a PDF is sent with, which the `VIEW` intent filter claims (M3 3.2, FR-VWR-008). */
    const val PDF_MIME = "application/pdf"

    /** The types a sender uses when it does not know what a file is. A PDF sent with one of these is still a PDF. */
    private val GENERIC_TYPES = setOf("application/octet-stream", "*/*")

    /** The bytes every PDF file starts with. */
    private const val PDF_SIGNATURE = "%PDF-"

    const val EXTRA_MODE = "app.openscanner.extra.MODE"
    const val EXTRA_DOCUMENT = "app.openscanner.extra.DOCUMENT"
    const val EXTRA_WORK_ID = "app.openscanner.extra.WORK_ID"
    const val EXTRA_HELD_BATCH = "app.openscanner.extra.HELD_BATCH"

    /** The class name of the optional launcher icon that goes straight to the camera. */
    const val SCAN_ALIAS = "app.openscanner.app.ScanLauncherAlias"

    /** The screen [intent] asks for, or null when it only asks for the app. */
    fun routeFor(intent: Intent?): NavKey? {
        intent ?: return null
        return when {
            intent.component?.className == SCAN_ALIAS -> CameraRoute()

            intent.action == ACTION_SCAN -> CameraRoute(
                documentId = intent.getStringExtra(EXTRA_DOCUMENT),
                modeId = intent.getStringExtra(EXTRA_MODE),
            )

            intent.action == ACTION_OPEN -> intent.getStringExtra(EXTRA_DOCUMENT)?.let { DocumentRoute(it) }

            intent.action == ACTION_IMPORT_PROGRESS -> ImportRoute(workId = intent.getStringExtra(EXTRA_WORK_ID))

            intent.action == ACTION_IMPORT_HELD -> intent.getStringExtra(EXTRA_HELD_BATCH)?.let { ImportRoute(held = it) }

            intent.action == SendingLaunch.ACTION -> SendingRoute

            // A PDF another app sends to be read: opened in place, not imported (M3 3.2, FR-VWR-008).
            isPdfView(intent) -> intent.data?.let { ExternalViewerRoute(uri = it.toString()) }

            else -> null
        }
    }

    /**
     * The route as it can be opened now (R15a-004). A shortcut, a widget or a pinned launcher icon can name a document that has since
     * gone to Trash or been deleted. The camera must not resume such a document, so it opens as a new scan in the same mode; a document
     * screen for one goes to the library instead. [isLive] answers whether the document named by an id is live.
     */
    suspend fun openableRoute(route: NavKey, isLive: suspend (String) -> Boolean): NavKey = when (route) {
        is CameraRoute -> {
            val document = route.documentId
            if (document == null || isLive(document)) route else route.copy(documentId = null)
        }

        is DocumentRoute -> {
            if (isLive(route.documentId)) route else LibraryRoute
        }

        else -> {
            route
        }
    }

    /**
     * True for a request to view a PDF, which carries its address in the data (Gmail, WhatsApp, Files and Chrome send these). A
     * sender that does not know the type sends a generic one, and a PDF still counts when its name says so.
     */
    fun isPdfView(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_VIEW) return false
        val data = intent.data ?: return false
        return intent.type == PDF_MIME || (isGenericType(intent.type) && nameIsPdf(data))
    }

    /**
     * True for a view with a generic type whose name does not settle whether it is a PDF (a content address often has no
     * extension). Such a request is confirmed by its first bytes with [hasPdfSignature] before it is opened.
     */
    fun needsContentCheck(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_VIEW || !isGenericType(intent.type)) return false
        val data = intent.data ?: return false
        return !nameIsPdf(data)
    }

    /** True when the content at [uri] starts with the PDF signature. Reads only the first bytes, and runs off the main thread. */
    suspend fun hasPdfSignature(resolver: ContentResolver, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val head = ByteArray(PDF_SIGNATURE.length)
                var filled = 0
                while (filled < head.size) {
                    val count = stream.read(head, filled, head.size - filled)
                    if (count < 0) break
                    filled += count
                }
                filled == head.size && String(head, Charsets.US_ASCII) == PDF_SIGNATURE
            } == true
        }.getOrDefault(false)
    }

    private fun isGenericType(type: String?): Boolean = type != null && type in GENERIC_TYPES

    private fun nameIsPdf(uri: Uri): Boolean =
        uri.lastPathSegment?.substringAfterLast('.', "")?.equals("pdf", ignoreCase = true) == true

    /** An intent that opens the document [documentId], for a widget to hold. */
    fun openIntent(packageName: String, documentId: String): Intent =
        Intent(ACTION_OPEN)
            .setComponent(ComponentName(packageName, "app.openscanner.app.MainActivity"))
            .putExtra(EXTRA_DOCUMENT, documentId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** An intent that opens the camera in [modeId], for a shortcut or a widget to hold. */
    fun scanIntent(packageName: String, modeId: String? = null, documentId: String? = null): Intent =
        Intent(ACTION_SCAN)
            .setComponent(ComponentName(packageName, "app.openscanner.app.MainActivity"))
            .putExtra(EXTRA_MODE, modeId)
            .putExtra(EXTRA_DOCUMENT, documentId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}
