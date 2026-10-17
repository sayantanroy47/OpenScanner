// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.engine.signature.PlacementGeometry
import app.openscanner.engine.signature.SignaturePlacement
import app.openscanner.feature.signature.impl.R as SignatureR
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One placed signature on its page (M3 3.4, FR-SIG-003): the picture, drawn turned, with the gestures that move, resize and turn it.
 *
 * The box is the picture's unrotated rectangle, so every gesture's delta is in the box's own frame. The picture turns inside the box,
 * and the handles are siblings drawn over the box, so a touch on a handle is never taken by the move. A gesture reports its delta as
 * it happens, and the ViewModel saves the placement once when the finger lifts.
 */
@Composable
internal fun PlacedSignature(
    placement: SignaturePlacement,
    context: ViewerOverlayContext,
    picture: Bitmap?,
    selected: Boolean,
    onAction: (SignatureOverlayAction) -> Unit,
) {
    val origin = context.pageOrigin(placement.pageIndex) ?: return
    val page = context.pageSize(placement.pageIndex) ?: return
    val ppp = context.pixelsPerPoint
    if (ppp <= 0f) return
    val density = LocalDensity.current
    val leftPx = origin.x + placement.leftPt * ppp
    val topPx = origin.y + placement.topPt * ppp
    val widthPx = placement.widthPt * ppp
    val heightPx = placement.heightPt * ppp
    val id = placement.id
    // The gestures read the latest geometry, so a drag that changes the size keeps working on the current size.
    val frame by rememberUpdatedState(PlacedFrame(placement, ppp, page.width, page.height))
    val description = if (placement.isStamp) {
        stringResource(SignatureR.string.os_feature_signature_impl_stamp_placed_description, placement.pageIndex + 1)
    } else {
        stringResource(SignatureR.string.os_feature_signature_impl_placed_description, placement.pageIndex + 1)
    }
    val resizeLabel = stringResource(SignatureR.string.os_feature_signature_impl_resize_handle)
    val rotateLabel = stringResource(SignatureR.string.os_feature_signature_impl_rotate_handle)
    val frameShape = remember { RoundedCornerShape(FRAME_RADIUS) }

    Box(
        modifier = Modifier
            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
            .size(with(density) { DpSize(widthPx.toDp(), heightPx.toDp()) }),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .then(if (selected) Modifier.border(FRAME_WIDTH, OsTheme.colors.accent, frameShape) else Modifier)
                .pointerInput(id) {
                    detectTapGestures(onTap = { onAction(SignatureOverlayAction.Select(id)) })
                }
                .pointerInput(id) {
                    detectDragGestures(
                        onDragStart = { onAction(SignatureOverlayAction.Select(id)) },
                        onDrag = { change, drag ->
                            change.consume()
                            val now = frame
                            onAction(
                                SignatureOverlayAction.Move(
                                    id = id,
                                    dxPt = SignatureOverlayModel.pointsOf(drag.x, now.ppp),
                                    dyPt = SignatureOverlayModel.pointsOf(drag.y, now.ppp),
                                    pageWidthPt = now.pageWidth,
                                    pageHeightPt = now.pageHeight,
                                ),
                            )
                        },
                        onDragEnd = {
                            val now = frame
                            onAction(SignatureOverlayAction.EndGesture(id, snap = true, now.pageWidth, now.pageHeight))
                        },
                        onDragCancel = {
                            val now = frame
                            onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
                        },
                    )
                },
        ) {
            val stamp = placement.stampText
            if (stamp != null) {
                // A date stamp is text in the chosen ink, sized to the box's height, as Finalize writes it.
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationZ = placement.rotationDegrees },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = stamp,
                        style = TextStyle(fontSize = (maxHeight.value * STAMP_TEXT_FRACTION).sp),
                        color = placement.colourRgb?.let { Color(it or OPAQUE_ALPHA) } ?: OsTheme.colors.ink,
                        maxLines = 1,
                    )
                }
            } else if (picture != null) {
                Image(
                    bitmap = picture.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    colorFilter = placement.colourRgb?.let { ColorFilter.tint(Color(it or OPAQUE_ALPHA)) },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationZ = placement.rotationDegrees },
                )
            }
        }
        if (selected) {
            // The corner resizes the picture about its centre; the drag along the diagonal is the change in size.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(HANDLE_TOUCH)
                    .semantics { contentDescription = resizeLabel }
                    .pointerInput(id) {
                        detectDragGestures(
                            onDrag = { change, drag ->
                                change.consume()
                                val now = frame
                                val current = now.placement
                                val factor = SignatureOverlayModel.scaleFactorOf(
                                    dxPt = SignatureOverlayModel.pointsOf(drag.x, now.ppp),
                                    dyPt = SignatureOverlayModel.pointsOf(drag.y, now.ppp),
                                    widthPt = current.widthPt,
                                    heightPt = current.heightPt,
                                )
                                onAction(SignatureOverlayAction.Resize(id, factor, now.pageWidth, now.pageHeight))
                            },
                            onDragEnd = {
                                val now = frame
                                onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
                            },
                            onDragCancel = {
                                val now = frame
                                onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(HANDLE_VISIBLE)
                        .clip(CircleShape)
                        .background(OsTheme.colors.accent),
                )
            }
            // The knob above the picture turns it. A sideways drag moves the knob along the circle it sits on.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .size(HANDLE_TOUCH)
                    .semantics { contentDescription = rotateLabel }
                    .pointerInput(id) {
                        detectDragGestures(
                            onDrag = { change, drag ->
                                change.consume()
                                val now = frame
                                val radius = max(now.placement.heightPt / 2f, PlacementGeometry.MIN_SIZE_PT / 2f)
                                onAction(
                                    SignatureOverlayAction.Turn(
                                        id = id,
                                        degrees = SignatureOverlayModel.turnOf(
                                            dxPt = SignatureOverlayModel.pointsOf(drag.x, now.ppp),
                                            radiusPt = radius,
                                        ),
                                    ),
                                )
                            },
                            onDragEnd = {
                                val now = frame
                                onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
                            },
                            onDragCancel = {
                                val now = frame
                                onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(HANDLE_VISIBLE)
                        .clip(CircleShape)
                        .background(OsTheme.colors.accent),
                )
            }
        }
    }
}

/** What a gesture needs from the placement's frame on the screen, read when the gesture reports. */
private class PlacedFrame(
    val placement: SignaturePlacement,
    val ppp: Float,
    val pageWidth: Float,
    val pageHeight: Float,
)

/** A date stamp's text is this much of its box's height, so it sits inside the box like the Finalize text does. */
private const val STAMP_TEXT_FRACTION = 0.7f
private const val OPAQUE_ALPHA = 0xFF000000.toInt()

private val FRAME_RADIUS = 4.dp
private val FRAME_WIDTH = 1.5.dp
private val HANDLE_TOUCH = 48.dp
private val HANDLE_VISIBLE = 14.dp
