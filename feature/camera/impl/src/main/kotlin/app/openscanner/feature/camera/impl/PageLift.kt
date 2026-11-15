// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.PageThumbnail
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The page lift (idea board 19): the moment a page is taken, it rises off the viewfinder as the flat, straightened
 * sheet the camera made of it, holds for a beat so you can see the crop worked, then drops onto the tray, where the
 * count ticks up.
 *
 * It plays once per page taken ([pageCount] going up after a capture) and waits a moment for that page's thumbnail; a page whose picture
 * is not ready in time simply appears in the tray, as it always did. Under reduce motion it never plays.
 *
 * @param thumbnail the newest page's picture, or null while it is being made.
 * @param trayBounds where the tray's stack is, in window coordinates, so the sheet lands on it.
 */
@Composable
internal fun PageLift(
    pageCount: Int,
    thumbnail: String?,
    trayBounds: Rect?,
    modifier: Modifier = Modifier,
    /** True while the shutter is taking a picture. Only a page that follows a capture lifts. */
    capturing: Boolean = false,
) {
    if (!OsTheme.motion.animationsEnabled) return
    // Armed by a capture, so the pages of a document reopened to add more do not lift when they load.
    val armed = remember { booleanArrayOf(false) }
    if (capturing) armed[0] = true
    var shown by remember { mutableStateOf<String?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val lift = remember { Animatable(0f) }
    val fly = remember { Animatable(0f) }
    val latestThumbnail by rememberUpdatedState(thumbnail)
    val lastCount = remember { intArrayOf(pageCount) }

    LaunchedEffect(pageCount) {
        // A change of count cancels the lift that was on its way, and that lift never reaches its own `shown = null`: left
        // as it was, the sheet would hang over the viewfinder part way along its flight. Every run starts with the sheet down.
        shown = null
        val added = pageCount > lastCount[0]
        lastCount[0] = pageCount
        if (!added || !armed[0]) return@LaunchedEffect
        armed[0] = false
        val path = withTimeoutOrNull(THUMBNAIL_WAIT_MILLIS) {
            snapshotFlow { latestThumbnail }.filterNotNull().first()
        } ?: return@LaunchedEffect
        shown = path
        lift.snapTo(0f)
        fly.snapTo(0f)
        lift.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 300f))
        delay(HOLD_MILLIS)
        fly.animateTo(1f, tween(FLY_MILLIS, easing = FastOutSlowInEasing))
        shown = null
    }

    val path = shown ?: return
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.boundsInWindow().topLeft },
        contentAlignment = Alignment.Center,
    ) {
        val sheetWidth = maxWidth * SHEET_WIDTH
        val sheetHeight = sheetWidth * SHEET_ASPECT
        Box(
            Modifier
                .size(sheetWidth, sheetHeight)
                .graphicsLayer {
                    val l = lift.value
                    val f = fly.value
                    // Rising: from tilted away like a page on a desk, to flat and a little lifted.
                    rotationX = (1f - l.coerceIn(0f, 1.2f)) * START_TILT
                    cameraDistance = 14f * density
                    val restScale = 0.9f + 0.1f * l
                    // Flying: towards the tray's centre, shrinking to its size and turning slightly as it lands.
                    val tray = trayBounds
                    val centre = Offset(maxWidth.toPx() / 2f, maxHeight.toPx() / 2f)
                    // The tray's centre in this box's own coordinates; without a tray, low on the left where it sits.
                    val target = tray?.let { Offset(it.center.x - origin.x, it.center.y - origin.y) }
                        ?: Offset(centre.x * 0.35f, centre.y * 1.85f)
                    translationX = (target.x - centre.x) * f
                    translationY = (target.y - centre.y) * f - (1f - f) * 10.dp.toPx() * l
                    val trayScale = tray?.let { it.width / size.width } ?: 0.2f
                    val s = restScale + (trayScale - restScale) * f
                    scaleX = s
                    scaleY = s
                    rotationZ = -6f * f
                    alpha = if (f > 0.92f) (1f - f) / 0.08f else 1f
                    shadowElevation = (6f + 22f * l * (1f - f)).dp.toPx()
                    shape = RoundedCornerShape(3.dp)
                    clip = true
                },
        ) {
            PageThumbnail(
                path = path,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

/** How wide the lifted sheet is, as a share of the screen, and its height for its width (A-series paper). */
private const val SHEET_WIDTH = 0.62f
private const val SHEET_ASPECT = 1.4142f

/** The page starts tipped back like paper on a desk seen at an angle. */
private const val START_TILT = 24f

private const val THUMBNAIL_WAIT_MILLIS = 1500L
private const val HOLD_MILLIS = 380L
private const val FLY_MILLIS = 460
