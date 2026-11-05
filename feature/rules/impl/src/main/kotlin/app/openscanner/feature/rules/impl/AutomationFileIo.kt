// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream

/** The byte-order mark a text editor may write at the start of a UTF-8 file. */
private const val BYTE_ORDER_MARK: String = "\uFEFF"

/** The most an automation file may be. One is a few kilobytes of JSON; anything far larger is not one. */
internal const val MAX_AUTOMATION_FILE_BYTES: Int = 256 * 1024

/**
 * The text of an automation or recipe file the person picked, or null when it cannot be read or is larger than
 * [MAX_AUTOMATION_FILE_BYTES]. The reading stops at the limit, so a huge file is never held in memory.
 */
internal fun readAutomationFile(context: Context, uri: Uri): String? {
    val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
    return stream.use { input ->
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = runCatching { input.read(chunk) }.getOrElse { return null }
            if (read < 0) break
            total += read
            if (total > MAX_AUTOMATION_FILE_BYTES) return null
            buffer.write(chunk, 0, read)
        }
        // A file saved by an editor on Windows starts with a byte-order mark, which is not JSON: it is dropped (A11e).
        buffer.toString(Charsets.UTF_8.name()).removePrefix(BYTE_ORDER_MARK)
    }
}

/**
 * Writes an automation file to the place the person chose. False when it cannot be opened or written. The mode is "wt": a plain "w"
 * may not truncate a file that already exists, so a shorter file written over a longer one would keep the old tail and not parse.
 */
internal fun writeAutomationFile(context: Context, uri: Uri, text: String): Boolean {
    val stream = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull() ?: return false
    return runCatching { stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) } }.isSuccess
}
