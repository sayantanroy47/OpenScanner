// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.engine.imaging.RedactRegion

/**
 * The parts of one page an export blacks out before it is written (FR-SND-018).
 *
 * A masked copy is an export, so it carries its masks in the [ExportSpec] and gets its own cache entry. The original
 * page is read and never written, which is what keeps the share-safe copy a copy.
 */
data class PageMask(
    /** The page's index in its document, the same index an [ExportPage] carries. */
    val pageIndex: Int,
    val regions: List<RedactRegion>,
)
