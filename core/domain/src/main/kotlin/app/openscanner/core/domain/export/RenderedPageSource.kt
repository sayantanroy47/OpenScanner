// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.model.Document
import app.openscanner.core.model.Page
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * The pages an export needs, **as the user sees them** (FR-EDT-007, M1 1.6-13).
 *
 * An export of the originals is an export of the photographs: uncropped, unstraightened, unfiltered, however much the
 * user did in the review screen. This reads each page through the renderer instead, which produces (or finds, when the
 * recipe has not changed) the same render the screen showed, so what is shared is what was approved.
 *
 * It also answers the question the export cache needs answered: [contentKey] names exactly what a page is *right now*
 * (its recipe and the engines that would render it), so an edit changes the key and a stale export is never served.
 */
class RenderedPageSource(
    private val renderer: PageRenderer,
    private val pagesOf: suspend (Document) -> List<Page>,
    private val dispatchers: AppDispatchers,
) : PageSource {
    override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> =
        withContext(dispatchers.io) {
            selected(document, spec).mapNotNull { page ->
                val render = renderer.render(page).getOrNull() ?: return@mapNotNull null
                val bytes = runCatching { File(render.path).readBytes() }.getOrNull() ?: return@mapNotNull null
                ExportPage(
                    index = page.index,
                    jpeg = bytes,
                    widthPx = if (render.widthPx > 0) render.widthPx else page.width,
                    heightPx = if (render.heightPx > 0) render.heightPx else page.height,
                    recipe = page.recipe,
                )
            }
        }

    override suspend fun contentKey(document: Document, spec: ExportSpec): String = withContext(dispatchers.io) {
        val parts = selected(document, spec).joinToString("|") { page ->
            "${page.id.value}:${page.originalHash()}:${renderer.renderKey(page, page.recipe)}"
        }
        MessageDigest.getInstance("SHA-256").digest(parts.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private suspend fun selected(document: Document, spec: ExportSpec): List<Page> {
        val all = pagesOf(document)
        return spec.pageRange.indices(all.size).mapNotNull { index -> all.getOrNull(index) }
    }

    /** The original's size and modification time: cheap, and changes whenever the file does. */
    private fun Page.originalHash(): String = File(originalPath).let { "${it.length()}-${it.lastModified()}" }
}
