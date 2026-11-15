// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OnWhitePaper
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.WorkbenchJob

/*
 * What the tools draw on the desk (the page under the header). The live results here are drawn from the state the tool already holds: a
 * cover picture, the pages of each part, the stamps as they will be written. They are previews of the result, not the written file.
 */

/** The share of a write that is done, from zero to one. A write that has not counted its pages is at zero. */
internal fun writeFraction(done: Int, total: Int): Float = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

/**
 * The Working job of a write that has counted its pages, with its real count ("Page 3 of 12"). Null when the write is not running, or
 * has not counted its pages yet: a job that cannot count is not shown as working (R.1), so the screen keeps its options instead.
 */
@Composable
internal fun workingJobOrNull(
    title: String,
    busy: Boolean,
    done: Int,
    total: Int,
    /** What the Stop button does, or null when the write cannot be stopped (A6b-020). */
    onStop: (() -> Unit)? = null,
): WorkbenchJob.Working? {
    if (!busy || total <= 0) return null
    return WorkbenchJob.Working(title = title, fraction = writeFraction(done, total), count = osPageOf(done, total), onStop = onStop)
}

/** Which part each of [pageCount] pages goes into, by part index, or -1 for a page no part names. Pure, so it is tested on the JVM. */
internal fun partOfEachPage(pageCount: Int, parts: List<List<Int>>): List<Int> {
    val owner = IntArray(pageCount.coerceAtLeast(0)) { -1 }
    parts.forEachIndexed { part, pages ->
        for (page in pages) if (page in owner.indices) owner[page] = part
    }
    return owner.toList()
}

/**
 * The first page of a document on the desk: its cover picture, with a short state label in its corner when [badge] is set. The
 * picture is the library's own, so a page that has no picture yet shows the paper.
 */
@Composable
internal fun CoverDesk(
    thumbPath: String?,
    description: String?,
    modifier: Modifier = Modifier,
    badge: String? = null,
) {
    Box(modifier) {
        PageThumbnail(path = thumbPath, contentDescription = description, modifier = Modifier.fillMaxSize())
        if (badge != null) DeskBadge(text = badge, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
    }
}

/** A short state label on the desk, such as "Needs a password to open": text, so it reads without an icon. */
@Composable
internal fun DeskBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = OsTheme.colors.ink,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(OsTheme.colors.surfaceRaised)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * The pages of a split on the desk: one page per page of the document, drawn as the viewer draws it (DF1-006), shaded by the part it goes
 * into and numbered. With [parts] unknown (the size mode, which measures each page first) the pages are all the same colour. A page whose
 * picture is not drawn yet, or cannot be drawn, shows paper.
 */
@Composable
internal fun PartsDesk(
    pageCount: Int,
    parts: List<List<Int>>?,
    /** The picture of a page (from zero) at a width, or null when it has none. */
    pictureOf: suspend (Int, Int) -> String?,
    description: String,
    modifier: Modifier = Modifier,
) {
    val owners = partOfEachPage(pageCount, parts.orEmpty())
    val palette = listOf(OsTheme.colors.accent, OsTheme.colors.success, OsTheme.colors.warning, OsTheme.colors.accentSoft)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 44.dp),
        modifier = modifier.semantics { contentDescription = description },
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(count = pageCount) { index ->
            val owner = owners.getOrElse(index) { -1 }
            val picture by produceState<String?>(null, index) { value = pictureOf(index, STRIP_PICTURE_PX) }
            Box(
                Modifier
                    .aspectRatio(A4_ASPECT)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (owner >= 0) palette[owner % palette.size].copy(alpha = PART_SHADE) else OsTheme.colors.field),
            ) {
                // The part's shade shows as a frame around the page, so the page itself is not covered by it.
                TurnedPageThumbnail(
                    path = picture,
                    quarterTurns = 0,
                    description = null,
                    modifier = Modifier.fillMaxSize().padding(3.dp),
                )
                Text(
                    text = "${index + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OsTheme.colors.ink,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .clip(RoundedCornerShape(4.dp))
                        .background(OsTheme.colors.surfaceRaised)
                        .padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/**
 * The first page of a result on the desk, with the stamps drawn where they will be written: the header and the footer in the middle,
 * the exhibit label and the Bates number in the corners, and the watermark across the page.
 */
@Composable
internal fun StampedDesk(
    thumbPath: String?,
    preview: StampPreview,
    description: String,
    modifier: Modifier = Modifier,
    /** The image watermark, drawn decoded, or null for none. */
    watermarkPicture: ImageBitmap? = null,
    /** The quarter turns the page shows beyond its file's own orientation (A6-010). */
    quarterTurns: Int = 0,
) {
    // The page is white paper once its picture loads, so its stamps and watermark are drawn in the paper's ink, not the theme's: in a dark
    // theme the theme's ink is near-white, and it read as white text on a white page.
    OnWhitePaper {
        Box(modifier.background(Color.White).semantics { contentDescription = description }) {
            TurnedPageThumbnail(path = thumbPath, quarterTurns = quarterTurns, description = null, modifier = Modifier.fillMaxSize())
            StampText(preview.header, Alignment.TopCenter)
            StampText(preview.exhibit, Alignment.TopEnd)
            StampText(preview.footer, Alignment.BottomCenter)
            StampText(preview.bates, Alignment.BottomEnd)
            preview.watermark?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleMedium,
                    color = OsTheme.colors.inkMuted.copy(alpha = preview.watermarkOpacity),
                    modifier = Modifier
                        .align(Alignment.Center)
                        // A PDF angle turns anticlockwise; the desk turns clockwise.
                        .rotate(-preview.watermarkRotation),
                )
            }
            watermarkPicture?.let { picture ->
                Image(
                    bitmap = picture,
                    contentDescription = null,
                    alpha = preview.watermarkOpacity,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(WATERMARK_PICTURE_SHARE)
                        .rotate(-preview.watermarkRotation),
                )
            }
        }
    }
}

@Composable
private fun BoxScope.StampText(text: String?, alignment: Alignment) {
    if (text == null) return
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = OsTheme.colors.ink,
        modifier = Modifier.align(alignment).padding(10.dp),
    )
}

/** How strongly a part's pages are shaded on the desk: light enough that the page number stays easy to read. */
private const val PART_SHADE = 0.35f

/** The share of the desk's width an image watermark takes: a picture the size of a page is far too large to read across. */
private const val WATERMARK_PICTURE_SHARE = 0.4f

/** The width a page picture is drawn at for a strip tile, and for the desk (A6-010). */
internal const val STRIP_PICTURE_PX = 240
internal const val DESK_PICTURE_PX = 1000

/**
 * A page's picture as the page shows it: turned by [quarterTurns] clockwise quarter turns, fitted inside its box on paper. A quarter turn
 * swaps the picture's width and height, so the turned picture still fills the box it was given. A page with no picture yet shows paper.
 */
@Composable
internal fun TurnedPageThumbnail(
    path: String?,
    quarterTurns: Int,
    description: String?,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val turned = quarterTurns % 2 == 1
        PageThumbnail(
            path = path,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.Center)
                .size(width = if (turned) maxHeight else maxWidth, height = if (turned) maxWidth else maxHeight)
                .rotate(QUARTER_DEGREES * quarterTurns),
        )
    }
}

/**
 * One page as a tile of a strip: its picture under its number, framed when [chosen]. [marked] puts a dot in the corner, for a page
 * chosen for extraction. The gestures are the caller's, through [modifier].
 */
@Composable
internal fun PageTile(
    picture: String?,
    quarterTurns: Int,
    number: String,
    chosen: Boolean,
    marked: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (chosen) OsTheme.colors.accentSoft else OsTheme.colors.field)
            .then(if (chosen) Modifier.border(2.dp, OsTheme.colors.accent, shape) else Modifier)
            .padding(4.dp),
    ) {
        TurnedPageThumbnail(path = picture, quarterTurns = quarterTurns, description = null, modifier = Modifier.fillMaxSize())
        Text(
            text = number,
            style = MaterialTheme.typography.labelSmall,
            color = OsTheme.colors.ink,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(4.dp))
                .background(OsTheme.colors.surfaceRaised)
                .padding(horizontal = 4.dp),
        )
        if (marked) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(OsTheme.colors.accent),
            )
        }
    }
}

private val QUARTER_DEGREES = 90f
