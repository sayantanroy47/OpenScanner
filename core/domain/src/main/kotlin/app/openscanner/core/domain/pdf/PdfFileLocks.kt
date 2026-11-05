// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One lock per PDF file, shared by every write of that file (A4c).
 *
 * A page edit, a content edit, a compression in place, a version restore, a bookmark or page-label save, a make-searchable and a
 * form save all write the same file, and each one works beside it in a working copy or a backup. Two of them at once would write
 * over each other's copy, so they run one at a time. Keyed by the absolute path, so every instance of the actions shares them.
 */
internal object PdfFileLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun of(file: File): Mutex = locks.getOrPut(file.absolutePath) { Mutex() }
}
