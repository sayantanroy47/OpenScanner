// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import android.annotation.SuppressLint
import android.content.Context
import app.openscanner.core.designsystem.R

/**
 * The bytes of the app's typeface, Mona Sans (variable), for the PDF writers that embed a font of their own (phase 5.5: page numbers,
 * watermarks and added text). The app's screens read the same file through [bundledBodyTypeface]; a PDF needs the bytes, not a typeface.
 *
 * Null when the resource cannot be read, so a step that needs the font reports it rather than writing text in no font at all.
 *
 * A font resource is the file itself, so it opens as a raw resource; lint's ResourceType check expects only `R.raw` there.
 */
@SuppressLint("ResourceType")
fun monaSansFontBytes(context: Context): ByteArray? = runCatching {
    context.resources.openRawResource(R.font.mona_sans_variable).use { it.readBytes() }
}.getOrNull()
