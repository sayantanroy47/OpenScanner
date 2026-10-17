// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.pdf

import android.app.Service
import android.content.Intent
import android.os.HandlerThread
import android.os.IBinder
import android.os.Messenger
import android.os.Process
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.isolated.PdfWorkerHost
import app.openscanner.engine.pdf.isolated.PdfWorkerServer
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The PDF parser, in its own isolated process (phase 4.5, FR-SEC-013).
 *
 * The manifest declares this service `isolatedProcess` and `:pdfparse`, so MuPDF runs in a process that holds none of the app's data
 * and none of its permissions. It is bound by [app.openscanner.engine.pdf.isolated.IsolatedPdfEngine], which sends it a read-only
 * descriptor for each external file and receives rendered tiles and text back. Nothing else reaches it: the service is not exported.
 *
 * The process has its own [android.app.Application] instance, which the app skips the startup of (see `OpenScannerApplication`), so the
 * parser process builds no graph, opens no database, and starts no workers.
 *
 * The service owns one MuPDF engine and one request host, and serves messages on its own thread. A watchdog stop (a shutdown message)
 * ends the process at once, which the app sees as a death: that is the one way out of a parse that never returns.
 */
class PdfParseService : Service() {
    private var thread: HandlerThread? = null
    private var host: PdfWorkerHost? = null
    private var messenger: Messenger? = null

    override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val worker = PdfWorkerHost(MuPdfEngine(DefaultAppDispatchers()), scope)
        val looper = HandlerThread("pdf-parse").apply { start() }
        val server = PdfWorkerServer(worker) {
            // The app asked for a stop: release what is open, then end this process. The app sees the death and starts a fresh one.
            worker.close()
            Process.killProcess(Process.myPid())
        }
        host = worker
        thread = looper
        messenger = Messenger(server.handler(looper.looper))
    }

    override fun onBind(intent: Intent?): IBinder? = messenger?.binder

    /** The last client has gone: release the open documents. The system ends the process once nothing is bound to it. */
    override fun onUnbind(intent: Intent?): Boolean {
        host?.close()
        return false
    }

    override fun onDestroy() {
        host?.close()
        thread?.quitSafely()
        host = null
        thread = null
        messenger = null
        super.onDestroy()
    }
}
