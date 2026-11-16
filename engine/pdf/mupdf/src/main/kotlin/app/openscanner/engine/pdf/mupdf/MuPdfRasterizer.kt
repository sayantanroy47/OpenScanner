// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Draws the pages of a PDF, or of a multi-page TIFF, with MuPDF (M1 1.12-03, 1.12-04).
 *
 * One reader is opened per call and closed before it returns: a page is drawn when the importer asks for it and not before,
 * so an import of a hundred-page PDF holds one page's bitmap at a time. A loop over many pages uses [withPages], which keeps
 * one reader open for the loop instead of reparsing the file for every page.
 */
class MuPdfRasterizer(
    private val dispatchers: AppDispatchers,
) : DocumentRasterizer, RgbPageRasterizer {
    override suspend fun pageCount(file: File): Int = withContext(dispatchers.io) {
        withReader(file) { handle -> NativePdfReader.pageCount(handle).coerceAtLeast(0) } ?: 0
    }

    /**
     * Why [file] cannot be read as pages, or null when it can. [pageCount] answers 0 for all of these; a caller that has to say which
     * one (a password, or a damaged file) asks here (A5-019).
     */
    override suspend fun openFailure(file: File): PdfOpenFailure? = withContext(dispatchers.io) {
        val handle = runCatching { NativePdfReader.open(file.absolutePath) }.getOrDefault(0L)
        try {
            when {
                handle == 0L || !NativePdfReader.isOpen(handle) -> PdfOpenFailure.UNREADABLE

                NativePdfReader.needsPassword(handle) -> PdfOpenFailure.PASSWORD_REQUIRED

                else -> when (NativePdfReader.pageCount(handle)) {
                    in Int.MIN_VALUE..-1 -> PdfOpenFailure.UNREADABLE
                    0 -> PdfOpenFailure.NO_PAGES
                    else -> null
                }
            }
        } finally {
            if (handle != 0L) NativePdfReader.close(handle)
        }
    }

    override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage? =
        withContext(dispatchers.io) {
            withReader(file) { handle ->
                val drawn = cancellable { cookie -> NativePdfReader.renderRgb(handle, index, dpi, maxLongEdgePx, cookie) }
                if (drawn.size == 3) {
                    RgbPage(width = drawn[1] as Int, height = drawn[2] as Int, rgb = drawn[0] as ByteArray)
                } else {
                    null
                }
            }
        }

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
        withContext(dispatchers.io) {
            withReader(file) { handle ->
                val drawn = cancellable { cookie -> NativePdfReader.renderJpeg(handle, index, dpi, maxLongEdgePx, JPEG_QUALITY, cookie) }
                if (drawn.size == 3) {
                    RasterizedPage(drawn[0] as ByteArray, drawn[1] as Int, drawn[2] as Int)
                } else {
                    null
                }
            }
        }

    /**
     * Keeps one reader open for the whole of [block], so a loop over pages parses the file once. The reader is not thread-safe,
     * so pages are drawn one at a time. A file that cannot be opened renders every page as null, as [render] does.
     */
    override suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T = withPages(file, null, block)

    /** As [withPages], for a file that needs [password] to open (R10c-011); a password that does not open it draws nothing. */
    override suspend fun <T> withPages(file: File, password: String?, block: suspend (PageRenderer) -> T): T =
        withOpenReader(file, password) { reader ->
            block(
                PageRenderer { index, dpi, maxLongEdgePx ->
                    reader.draw { handle, cookie ->
                        val drawn = NativePdfReader.renderJpeg(handle, index, dpi, maxLongEdgePx, JPEG_QUALITY, cookie)
                        if (drawn.size == 3) RasterizedPage(drawn[0] as ByteArray, drawn[1] as Int, drawn[2] as Int) else null
                    }
                },
            )
        }

    /** As [withPages], for three-channel pictures: one reader for the whole of [block]. */
    override suspend fun <T> withRgbPages(file: File, block: suspend (RgbPageRenderer) -> T): T =
        withOpenReader(file) { reader ->
            block(
                RgbPageRenderer { index, dpi, maxLongEdgePx ->
                    reader.draw { handle, cookie ->
                        val drawn = NativePdfReader.renderRgb(handle, index, dpi, maxLongEdgePx, cookie)
                        if (drawn.size ==
                            3
                        )
                            RgbPage(width = drawn[1] as Int, height = drawn[2] as Int, rgb = drawn[0] as ByteArray)
                        else
                            null
                    }
                },
            )
        }

    /** One reader held open across pages; [draw] runs one native draw at a time, on the IO dispatcher. */
    private inner class OpenReader(private val handle: Long) {
        private val lock = Mutex()

        /** Set under [lock] when the native reader is freed; guarded by it, so no draw can start on a freed handle. */
        private var closed = false

        /**
         * [drawOn] run on the reader, or null when the file could not be opened or the reader is closed already: a renderer kept
         * past the end of its block would otherwise draw through a handle the close below has freed (M2-018).
         */
        suspend fun <R> draw(drawOn: (handle: Long, cookie: Long) -> R?): R? =
            if (handle == 0L) {
                null
            } else {
                lock.withLock { if (closed) null else withContext(dispatchers.io) { cancellable { cookie -> drawOn(handle, cookie) } } }
            }

        /** Frees the native reader once the draw in progress, if any, has finished. */
        suspend fun close() {
            if (handle == 0L) return
            lock.withLock {
                if (!closed) {
                    closed = true
                    NativePdfReader.close(handle)
                }
            }
        }
    }

    /** Opens [file] once for the whole of [block], and closes the reader when [block] ends, cancelled or not. */
    private suspend fun <T> withOpenReader(file: File, password: String? = null, block: suspend (OpenReader) -> T): T {
        // Not cancellable, so a reader opened as the caller gives up still reaches the close below rather than leaking.
        val handle = withContext(dispatchers.io + NonCancellable) {
            val opened = runCatching { NativePdfReader.open(file.absolutePath) }.getOrDefault(0L)
            when {
                opened == 0L -> {
                    0L
                }

                // A file that needs a password opens only with one it accepts; without it every page would draw blank.
                NativePdfReader.isOpen(opened) && NativePdfReader.needsPassword(opened) &&
                    !(password?.isNotEmpty() == true && NativePdfReader.authenticate(opened, password)) -> {
                    NativePdfReader.close(opened)
                    0L
                }

                NativePdfReader.isOpen(opened) -> {
                    opened
                }

                else -> {
                    NativePdfReader.close(opened)
                    0L
                }
            }
        }
        val reader = OpenReader(handle)
        try {
            return block(reader)
        } finally {
            withContext(dispatchers.io + NonCancellable) { reader.close() }
        }
    }

    private inline fun <T> withReader(file: File, block: (Long) -> T): T? {
        val handle = runCatching { NativePdfReader.open(file.absolutePath) }.getOrDefault(0L)
        if (handle == 0L) return null
        return try {
            if (NativePdfReader.isOpen(handle)) block(handle) else null
        } finally {
            NativePdfReader.close(handle)
        }
    }

    /**
     * Runs one native draw under a cancellation cookie that the caller's cancellation aborts, so a cancelled import stops drawing its
     * page part way instead of finishing it at full resolution (R06b-013). An aborted draw comes back empty, and the withContext around
     * it then throws the cancellation. The cookie is freed under the same lock the abort takes, so an abort never touches a freed one.
     */
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <R> cancellable(draw: (cookie: Long) -> R): R {
        val cookie = NativePdfReader.newCookie()
        val guard = Any()
        var freed = false
        val watcher = if (cookie == 0L) {
            null
        } else {
            currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) {
                synchronized(guard) { if (!freed) NativePdfReader.abortCookie(cookie) }
            }
        }
        try {
            return draw(cookie)
        } finally {
            watcher?.dispose()
            if (cookie != 0L) {
                synchronized(guard) {
                    freed = true
                    NativePdfReader.freeCookie(cookie)
                }
            }
        }
    }

    private companion object {
        /** An imported page is an original: it is encoded once, here, and the pipeline reads it from then on. */
        const val JPEG_QUALITY = 92
    }
}
