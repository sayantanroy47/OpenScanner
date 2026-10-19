// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.Document
import kotlinx.coroutines.withContext

/**
 * The pages an export needs, read from the originals (Phase 4).
 *
 * `rendered = true` asks for the pipeline's renders, which do not exist yet: Phase 5 adds a second
 * implementation that resolves them and this one stays as the fallback for a page whose render has
 * not been produced. The class is deliberately the only place that knows the difference, so
 * [ExportDocument] never has to.
 */
class OriginalPageSource(
    private val fileStore: FileStore,
    private val pagesOf: suspend (Document) -> List<app.openscanner.core.model.Page>,
    private val dispatchers: AppDispatchers,
) : PageSource {
    override suspend fun pages(
        document: Document,
        spec: ExportSpec,
        rendered: Boolean,
    ): List<ExportPage> = withContext(dispatchers.io) {
        val all = pagesOf(document)
        val selected = spec.pageRange.indices(all.size).mapNotNull { index -> all.getOrNull(index) }

        selected.mapNotNull { page ->
            val file = java.io.File(page.originalPath)
            if (!file.isFile || file.length() == 0L) return@mapNotNull null
            ExportPage(
                index = page.index,
                load = { file.readBytes() },
                widthPx = page.width,
                heightPx = page.height,
                recipe = page.recipe,
            )
        }
    }
}
