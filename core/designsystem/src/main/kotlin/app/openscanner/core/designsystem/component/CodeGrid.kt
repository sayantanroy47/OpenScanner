// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.min

/** The quiet zone a code is drawn with, in dp, so a scanner at a till finds the edges. */
private val CodeQuietZone = 12.dp

/** A code's height on screen. Wide retail codes read best at this height; a square code takes the same box. */
private val CodeHeight = 180.dp

/**
 * A barcode or QR code drawn crisp for a scanner (M2 6.6, FR-LIB-016).
 *
 * Every module is a whole number of pixels, so the edges are sharp at any density, and the colours are fixed black on white whatever
 * the theme is. A dark-theme ink on a dark background is a code no till can read, so the code does not follow the theme. [isDark] is
 * asked for each module; [width] and [height] are the module counts, quiet zone included.
 */
@Composable
fun OsCodeGrid(
    width: Int,
    height: Int,
    isDark: (x: Int, y: Int) -> Boolean,
    description: String,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(CodeHeight)
            .padding(CodeQuietZone)
            .background(CodeWhite)
            .semantics { contentDescription = description },
    ) {
        if (width <= 0 || height <= 0) return@Canvas
        val module = floor(min(size.width / width, size.height / height)).coerceAtLeast(1f)
        val left = (size.width - module * width) / 2f
        val top = (size.height - module * height) / 2f
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (isDark(x, y)) {
                    drawRect(
                        color = CodeBlack,
                        topLeft = Offset(left + x * module, top + y * module),
                        size = Size(module, module),
                    )
                }
            }
        }
    }
}

private val CodeBlack = Color(0xFF000000)
private val CodeWhite = Color(0xFFFFFFFF)
