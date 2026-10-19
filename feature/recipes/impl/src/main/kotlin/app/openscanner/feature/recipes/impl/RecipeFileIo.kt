// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream

/** The most a recipe file may be. A recipe is a few kilobytes of JSON; anything far larger is not a recipe. */
internal const val MAX_RECIPE_BYTES: Int = 256 * 1024

/**
 * The text of a recipe file the person picked, or null when it cannot be read or is larger than [MAX_RECIPE_BYTES]. The reading stops at the
 * limit, so a huge file is never held in memory.
 */
internal fun readRecipeText(context: Context, uri: Uri): String? {
    val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
    return stream.use { input ->
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = runCatching { input.read(chunk) }.getOrElse { return null }
            if (read < 0) break
            total += read
            if (total > MAX_RECIPE_BYTES) return null
            buffer.write(chunk, 0, read)
        }
        buffer.toString(Charsets.UTF_8.name())
    }
}

/** Writes a recipe's JSON to the file the person chose. False when the file cannot be opened or written. */
internal fun writeRecipeText(context: Context, uri: Uri, text: String): Boolean {
    val stream = runCatching { context.contentResolver.openOutputStream(uri) }.getOrNull() ?: return false
    return runCatching { stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) } }.isSuccess
}
