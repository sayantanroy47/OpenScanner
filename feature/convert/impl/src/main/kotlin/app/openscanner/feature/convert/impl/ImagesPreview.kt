// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.convert.ImageSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** The longest side the page preview decodes a picture to: enough to read the margins, far from a full scan's memory. */
private const val PREVIEW_EDGE_PX = 720

/** The longest side a strip thumbnail decodes to. */
private const val THUMB_EDGE_PX = 160

/** The start of a picture's header, where its orientation tag sits; the tag is in the first segment of a JPEG. */
private const val EXIF_HEADER_BYTES = 65_536

/** The most decoded pictures the cache holds, in bytes: enough for the strip and the page, not a gallery's worth. */
private const val PICTURE_CACHE_BYTES = 16 * 1024 * 1024

private const val BYTES_PER_PIXEL = 4

/**
 * The size of a picture, read from its header without decoding it, or null when the file is not a picture. The page's shape depends on
 * it, so it is read before the page is drawn.
 */
internal suspend fun readPictureSize(file: File): IntSize? = withContext(Dispatchers.IO) {
    if (!file.isFile) return@withContext null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
    // BitmapFactory reports the picture as it is stored; a camera's orientation tag turns it, and a quarter turn swaps the sides.
    // The tag sits in the header, so only the first bytes are read for it.
    val header = file.inputStream().use { input ->
        val buffer = ByteArray(EXIF_HEADER_BYTES)
        buffer.copyOf(maxOf(input.read(buffer), 0))
    }
    val quarterTurned = UprightBitmap.rotationOf(header) % 180 != 0
    if (quarterTurned) IntSize(bounds.outHeight, bounds.outWidth) else IntSize(bounds.outWidth, bounds.outHeight)
}

/**
 * The decoded pictures, by file, size and last change, so a tile that scrolls back into the strip is not decoded again.
 * It is bounded in bytes, and the least recently used picture goes first.
 */
private val pictureCache = object : LruCache<String, ImageBitmap>(PICTURE_CACHE_BYTES) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * BYTES_PER_PIXEL
}

/** The picture decoded small and turned upright, or null while it loads or when it cannot be read. */
@Composable
private fun rememberPictureBitmap(file: File?, maxEdge: Int): ImageBitmap? {
    val cached = file?.let { cachedPicture(it, maxEdge) }
    val bitmap by produceState<ImageBitmap?>(initialValue = cached, file?.absolutePath, maxEdge) {
        value = file?.let { picture ->
            withContext(Dispatchers.IO) { decodedPicture(picture, maxEdge) }
        }
    }
    return bitmap
}

/** The picture already decoded at [maxEdge], or null when it has not been decoded yet. */
private fun cachedPicture(file: File, maxEdge: Int): ImageBitmap? = pictureCache[pictureKey(file, maxEdge)]

/** The picture decoded at [maxEdge] and turned upright, from the cache when it is there. */
private fun decodedPicture(file: File, maxEdge: Int): ImageBitmap? {
    val key = pictureKey(file, maxEdge)
    pictureCache[key]?.let { return it }
    val decoded = UprightBitmap.decodeFile(file.absolutePath, maxEdge)?.asImageBitmap() ?: return null
    pictureCache.put(key, decoded)
    return decoded
}

private fun pictureKey(file: File, maxEdge: Int): String = "${file.absolutePath}@$maxEdge@${file.lastModified()}"

/**
 * The composed page, as the converter will make it: the picture in its box, and the margin drawn as a dashed guide when there is one.
 * The page itself (its paper and shape) is the workbench's; this draws what is on it. Nothing is drawn until the picture has loaded, so
 * the page is never a false picture.
 */
@Composable
internal fun ImagesPagePreview(
    picture: File?,
    layout: ImagesPageLayout,
    modifier: Modifier = Modifier,
) {
    val bitmap = rememberPictureBitmap(picture, PREVIEW_EDGE_PX)
    val guide = OsTheme.colors.inkFaint
    Canvas(modifier.fillMaxSize()) {
        val width = size.width
        val height = size.height
        if (bitmap != null) {
            drawImage(
                image = bitmap,
                dstOffset = IntOffset(
                    (layout.picture.left * width).roundToInt(),
                    (layout.picture.top * height).roundToInt(),
                ),
                dstSize = IntSize(
                    (layout.picture.width * width).roundToInt(),
                    (layout.picture.height * height).roundToInt(),
                ),
            )
        }
        if (layout.guideX > 0f || layout.guideY > 0f) {
            val left = layout.guideX * width
            val top = layout.guideY * height
            drawRect(
                color = guide,
                topLeft = Offset(left, top),
                size = Size(width - 2 * left, height - 2 * top),
                style = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                ),
            )
        }
    }
}

/**
 * The pictures in page order, as a row of small tiles under the page. Tapping a tile makes it the picture the page shows; the selected
 * one is outlined and named to TalkBack with its place.
 */
@Composable
internal fun PictureStrip(
    images: List<ImageSource>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        contentPadding = PaddingValues(horizontal = OsSpacing.xxs),
    ) {
        itemsIndexed(images) { index, image ->
            PictureTile(
                image = image,
                place = index + 1,
                selected = index == selected,
                onClick = { onSelect(index) },
            )
        }
    }
}

@Composable
private fun PictureTile(
    image: ImageSource,
    place: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val thumb = rememberPictureBitmap(image.file, THUMB_EDGE_PX)
    val label = stringResource(R.string.os_feature_convert_impl_picture_cd, place, image.name)
    val shape = RoundedCornerShape(OsSpacing.xs)
    // The number sits under the picture in its own row, and grows with the font: a fixed height put it over the picture at 200 %
    // (DF1-022).
    Column(
        Modifier
            .width(64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OsSpacing.xxs),
    ) {
        Box(
            Modifier
                .size(width = 56.dp, height = 72.dp)
                .clip(shape)
                .background(OsTheme.colors.card)
                .border(if (selected) 2.dp else 1.dp, if (selected) OsTheme.colors.ink else OsTheme.colors.outline, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                // The picture keeps its shape inside the frame: a landscape picture is letterboxed, not stretched.
                Canvas(Modifier.fillMaxSize()) {
                    val scale = minOf(size.width / thumb.width, size.height / thumb.height)
                    val width = (thumb.width * scale).roundToInt()
                    val height = (thumb.height * scale).roundToInt()
                    drawImage(
                        image = thumb,
                        dstOffset = IntOffset((size.width.roundToInt() - width) / 2, (size.height.roundToInt() - height) / 2),
                        dstSize = IntSize(width, height),
                    )
                }
            }
        }
        Text(
            text = place.toString(),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
