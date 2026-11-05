// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import app.openscanner.core.designsystem.R

/**
 * The bundled face as a platform [Typeface], for text the app sets outside Compose: the PDFs that flowed text becomes (FR-CNV-011).
 *
 * It is the same file as the interface's [monaSans] family, so a PDF made from a book is set in the app's own type. The platform falls
 * back to the sans-serif face if the resource cannot be loaded, which keeps a conversion working on a broken install.
 */
fun bundledBodyTypeface(context: Context): Typeface =
    // getFont throws NotFoundException for a missing resource rather than returning null, and the KDoc promises the
    // sans-serif fallback for exactly that case.
    runCatching { ResourcesCompat.getFont(context, R.font.mona_sans_variable) }.getOrNull() ?: Typeface.SANS_SERIF
