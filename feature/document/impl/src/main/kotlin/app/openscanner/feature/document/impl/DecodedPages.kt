// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File

/**
 * Pages decoded for the pager and the viewer, kept while they fit in an eighth of the heap. A decode at this size takes long
 * enough to show as a blank page, and the pager and the viewer both asked for it again each time a page came back on screen.
 *
 * The key carries the file's modification time, so a page whose picture was replaced on disk is decoded again, not shown stale.
 */
internal object DecodedPages {
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().byteCount
    }

    /**
     * The picture of [path] decoded at [edge] by [decode], from the cache when it is there. Call it off the main thread: the
     * file's modification time is read from disk.
     */
    fun load(path: String, edge: Int, decode: () -> ImageBitmap?): ImageBitmap? {
        val key = "$path|${File(path).lastModified()}|$edge"
        cache[key]?.let { return it }
        val decoded = decode() ?: return null
        cache.put(key, decoded)
        return decoded
    }
}
