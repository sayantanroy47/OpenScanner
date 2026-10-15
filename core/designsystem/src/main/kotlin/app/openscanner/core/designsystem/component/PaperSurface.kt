// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.PaperTokens
import kotlin.math.ceil

/**
 * The paper surface: the app's background, with its grain (M1 plan 1.2-02).
 *
 * The design says "everything else sits flat on a pre-baked paper texture" — the dock, the Scan orb, the
 * resume card and the camera controls are the only things that float. So this is the bottom layer of every
 * screen, and a screen that painted its own background instead would be a different colour from its
 * neighbour.
 *
 * ## The tile is decoded once and drawn by hand
 *
 * `drawWithCache` runs its block when the **size** changes and returns an `onDrawBehind` that runs each
 * frame, so the tile is decoded once per screen and the per-frame work is a handful of `drawImage` calls
 * over a cached bitmap. Nothing here animates: ARD §6 says the texture never moves.
 *
 * **Tiling is manual rather than a repeating painter,** because Compose exposes no repeat mode for a plain
 * bitmap draw — `ContentScale`/`TileMode` belong to painters, and `DrawScope.drawImage` takes a source and a
 * destination rect. The alternative would be an AGSL program to repeat a static 256-pixel square, which is a
 * great deal of machinery for the job.
 *
 * ## The frosted tier keeps the texture
 *
 * ADR-0011: the frosted tier keeps the texture and only the *glass* changes per tier. So this consults
 * neither `OsTheme.glass` nor `LocalGlassTier` — grain under glass is part of what makes glass read as
 * glass, and dropping it at the cheapest tier would make that tier look like a different app.
 *
 * ## Why a composable and not a modifier
 *
 * A modifier has to be applied by every screen, and the first screen that forgot would be visibly
 * different. As a `Box` a screen opts in by *using* it, and the shell and the screenshot rule both wrap
 * their content, so most of the app gets the paper without knowing this exists.
 */
@Composable
fun PaperSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val paper = OsTheme.paper
    val tile = paper.tileOrNull()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(OsTheme.colors.background)
            .then(if (tile == null) Modifier else Modifier.grain(paper, tile))
            .then(if (paper.lampAlpha > 0f) Modifier.lamp(paper) else Modifier),
    ) {
        content()
    }
}

/** The grain, drawn once for the size it is given. See [PaperSurface]. */
private fun Modifier.grain(paper: PaperTokens, tile: ImageBitmap): Modifier = drawWithCache {
    val alpha = paper.textureAlpha
    val tileWidth = tile.width.toFloat()
    val tileHeight = tile.height.toFloat()
    // The tiles carry their own warm tint, so this is normally null and the draw is the identity. It stays
    // because a theme may want to cast the paper, and a `ColorFilter` is the only per-draw way to do that.
    val filter = paper.channelScale?.let { (r, g, b) ->
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    r, 0f, 0f, 0f, 0f,
                    0f, g, 0f, 0f, 0f,
                    0f, 0f, b, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    } ?: paper.warmTint?.let { tint -> ColorFilter.tint(tint) }
    val srcSize = IntSize(tile.width, tile.height)
    // One column and one row past the edge: the last tile is clipped by the surface, and `ceil` is what
    // stops a 1-pixel uncovered strip when the size is not a multiple of 256.
    val columns = ceil(size.width / tileWidth).toInt()
    val rows = ceil(size.height / tileHeight).toInt()

    onDrawBehind {
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                translate(left = column * tileWidth, top = row * tileHeight) {
                    drawImage(
                        image = tile,
                        srcOffset = IntOffset.Zero,
                        srcSize = srcSize,
                        dstOffset = IntOffset.Zero,
                        dstSize = srcSize,
                        alpha = alpha,
                        colorFilter = filter,
                    )
                }
            }
        }
    }
}

/**
 * The desk lamp (idea board 27): warm light pooled in the top-left corner and falling off across the page. Drawn once
 * per size like the grain, and never animated: it is a property of the paper, not an effect.
 */
private fun Modifier.lamp(paper: PaperTokens): Modifier = drawWithCache {
    val radius = maxOf(size.width, size.height) * LAMP_REACH
    val light = Brush.radialGradient(
        colorStops = arrayOf(
            0f to paper.lampColor.copy(alpha = paper.lampAlpha),
            0.45f to paper.lampColor.copy(alpha = paper.lampAlpha * 0.38f),
            1f to paper.lampColor.copy(alpha = 0f),
        ),
        center = Offset(size.width * -0.08f, size.height * -0.06f),
        radius = radius,
    )
    onDrawBehind { drawRect(light) }
}

/** How far the lamp's light reaches, as a fraction of the screen's longer side. */
private const val LAMP_REACH = 0.95f

/**
 * The tile, or null when the theme ships flat paper.
 *
 * `imageResource` is a **composable** read, so the bitmap is produced during composition and captured by
 * `drawWithCache`; decoding inside the draw block would put a file read on the render path.
 *
 * A null [PaperTokens.textureRes] is a supported state rather than a bug — a second theme family may ship
 * flat paper, and `PaperTokens()` is the default — so this returns null instead of throwing.
 */
@Composable
private fun PaperTokens.tileOrNull(): ImageBitmap? {
    val res = textureRes ?: return null
    return ImageBitmap.imageResource(res)
}
