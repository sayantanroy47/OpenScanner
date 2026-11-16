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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.engine.signature.SignatureColours
import app.openscanner.engine.signature.SignaturePlacement
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import app.openscanner.feature.signature.impl.R as SignatureR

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
    val touchPx = with(density) { HANDLE_TOUCH.toPx() }
    val knobGapPx = with(density) { KNOB_GAP.toPx() }
    // The gestures read the latest geometry, so a drag that changes the size keeps working on the current size.
    val frame by rememberUpdatedState(PlacedFrame(placement, ppp, page.width, page.height, touchPx, knobGapPx))
    val description = if (placement.isStamp) {
        stringResource(SignatureR.string.os_feature_signature_impl_stamp_placed_description, placement.pageIndex + 1)
    } else {
        stringResource(SignatureR.string.os_feature_signature_impl_placed_description, placement.pageIndex + 1)
    }
    val selectLabel = stringResource(SignatureR.string.os_feature_signature_impl_select_placed)
    val resizeLabel = stringResource(SignatureR.string.os_feature_signature_impl_resize_handle)
    val rotateLabel = stringResource(SignatureR.string.os_feature_signature_impl_rotate_handle)
    val frameShape = remember { RoundedCornerShape(FRAME_RADIUS) }
    val biggerLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_bigger)
    val smallerLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_smaller)
    val turnLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_turn)
    val moveLeftLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_move_left)
    val moveRightLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_move_right)
    val moveUpLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_move_up)
    val moveDownLabel = stringResource(SignatureR.string.os_feature_signature_impl_action_move_down)

    // The TalkBack actions move the picture the way a finger does, in steps of [NUDGE_PT] points, and each change is saved when it is made.
    fun nudge(dxPt: Float, dyPt: Float) {
        val now = frame
        onAction(SignatureOverlayAction.Move(id, dxPt, dyPt, now.pageWidth, now.pageHeight))
        onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
    }
    fun resizeBy(factor: Float) {
        val now = frame
        onAction(SignatureOverlayAction.Resize(id, factor, now.pageWidth, now.pageHeight))
        onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
    }
    fun turnBy(degrees: Float) {
        val now = frame
        onAction(SignatureOverlayAction.Turn(id, degrees))
        onAction(SignatureOverlayAction.EndGesture(id, snap = false, now.pageWidth, now.pageHeight))
    }

    Box(
        modifier = Modifier
            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
            .size(with(density) { DpSize(widthPx.toDp(), heightPx.toDp()) }),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = description
                    this.selected = selected
                    // A screen reader's double tap selects it, so the bar's Remove and ink colours reach it without a drag.
                    onClick(label = selectLabel) {
                        onAction(SignatureOverlayAction.Select(id))
                        true
                    }
                    // A screen reader cannot drag, so each gesture is also offered as an action (A12c-037).
                    customActions = listOf(
                        CustomAccessibilityAction(biggerLabel) {
                            resizeBy(ENLARGE_FACTOR)
                            true
                        },
                        CustomAccessibilityAction(smallerLabel) {
                            resizeBy(1f / ENLARGE_FACTOR)
                            true
                        },
                        CustomAccessibilityAction(turnLabel) {
                            turnBy(TURN_STEP_DEGREES)
                            true
                        },
                        CustomAccessibilityAction(moveLeftLabel) {
                            nudge(-NUDGE_PT, 0f)
                            true
                        },
                        CustomAccessibilityAction(moveRightLabel) {
                            nudge(NUDGE_PT, 0f)
                            true
                        },
                        CustomAccessibilityAction(moveUpLabel) {
                            nudge(0f, -NUDGE_PT)
                            true
                        },
                        CustomAccessibilityAction(moveDownLabel) {
                            nudge(0f, NUDGE_PT)
                            true
                        },
                    )
                }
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
                            // Dropped on another page, the placement moves there, at the same place on it (A12c-038).
                            val target = pageHolding(context, now.placement)
                            val from = context.pageSize(now.placement.pageIndex)
                            val to = target?.let { context.pageSize(it) }
                            if (target != null && target != now.placement.pageIndex && from != null && to != null) {
                                onAction(
                                    SignatureOverlayAction.MoveToPage(
                                        id = id,
                                        page = target,
                                        fromWidthPt = from.width,
                                        fromHeightPt = from.height,
                                        pageWidthPt = to.width,
                                        pageHeightPt = to.height,
                                    ),
                                )
                            } else {
                                onAction(SignatureOverlayAction.EndGesture(id, snap = true, now.pageWidth, now.pageHeight))
                            }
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
                // A date stamp is text in the chosen ink, sized to the box's height, as Finalize writes it. The size is the box's,
                // not the reader's text size: a larger font setting would otherwise draw the stamp larger than the box it is
                // written into. With no chosen ink it is black, as Finalize writes it, not the theme's ink (light in dark mode).
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationZ = placement.rotationDegrees },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val stampSize = with(density) { (maxHeight * STAMP_TEXT_FRACTION).toSp() }
                    Text(
                        text = stamp,
                        style = TextStyle(fontSize = stampSize, lineHeight = stampSize),
                        color = Color((placement.colourRgb ?: SignatureColours.BLACK) or OPAQUE_ALPHA),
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
            // The frame turns with the picture (A12c-031): it is drawn in the picture's own frame, and it takes no touch.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = placement.rotationDegrees }
                    .border(FRAME_WIDTH, OsTheme.colors.accent, frameShape),
            )
            // The handles sit outside the picture, and they are placed where the turned picture has its corner and its top edge, so they
            // stay on it when it is turned (A12c-031). The corner knob is centred on the corner and the turn knob above the top edge. Drawn
            // inside the box, two 48 dp knobs covered the whole of a signature an inch tall, so a drag on it turned it instead of moving it.
            // The corner resizes the picture about its centre; the drag along the diagonal is the change in size.
            val radians = Math.toRadians(placement.rotationDegrees.toDouble())
            val cornerX = (widthPx / 2f) * cos(radians).toFloat() - (heightPx / 2f) * sin(radians).toFloat()
            val cornerY = (widthPx / 2f) * sin(radians).toFloat() + (heightPx / 2f) * cos(radians).toFloat()
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (widthPx / 2f + cornerX - touchPx / 2f).roundToInt(),
                            (heightPx / 2f + cornerY - touchPx / 2f).roundToInt(),
                        )
                    }
                    .size(HANDLE_TOUCH)
                    .semantics { contentDescription = resizeLabel }
                    .pointerInput(id) {
                        detectDragGestures(
                            onDrag = { change, drag ->
                                change.consume()
                                val now = frame
                                val current = now.placement
                                // The drag is read in the picture's own frame, so a turned picture grows along its own diagonal.
                                val (localX, localY) = unturned(drag.x, drag.y, current.rotationDegrees)
                                val factor = SignatureOverlayModel.scaleFactorOf(
                                    dxPt = SignatureOverlayModel.pointsOf(localX, now.ppp),
                                    dyPt = SignatureOverlayModel.pointsOf(localY, now.ppp),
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
            // The knob above the picture turns it by the angle the finger sweeps about the picture's centre.
            // The knob sits on the turned picture's top edge, a half height and a gap from its centre, along the picture's own up direction.
            val knobDistancePx = heightPx / 2f + touchPx / 2f + knobGapPx
            val knobX = knobDistancePx * sin(Math.toRadians(placement.rotationDegrees.toDouble())).toFloat()
            val knobY = -knobDistancePx * cos(Math.toRadians(placement.rotationDegrees.toDouble())).toFloat()
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (widthPx / 2f + knobX - touchPx / 2f).roundToInt(),
                            (heightPx / 2f + knobY - touchPx / 2f).roundToInt(),
                        )
                    }
                    .size(HANDLE_TOUCH)
                    .semantics { contentDescription = rotateLabel }
                    .pointerInput(id) {
                        detectDragGestures(
                            onDrag = { change, drag ->
                                change.consume()
                                val now = frame
                                // The finger from the picture's centre, in pixels. The knob does not move while the picture turns:
                                // its centre is half a knob plus the gap above the top edge, which is half the height above the centre.
                                val halfHeightPx = now.placement.heightPt * now.ppp / 2f
                                val turnRadians = Math.toRadians(now.placement.rotationDegrees.toDouble())
                                val distancePx = halfHeightPx + now.touchPx / 2f + now.knobGapPx
                                val toX = change.position.x + distancePx * sin(turnRadians).toFloat() - now.touchPx / 2f
                                val toY = change.position.y - distancePx * cos(turnRadians).toFloat() - now.touchPx / 2f
                                onAction(
                                    SignatureOverlayAction.Turn(
                                        id = id,
                                        degrees = SignatureOverlayModel.sweptAngle(
                                            fromDx = toX - drag.x,
                                            fromDy = toY - drag.y,
                                            toDx = toX,
                                            toDy = toY,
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

/**
 * The page whose area on the screen holds the centre of [placement], or null when it is over no visible page (A12c-038). A page is read
 * from its origin and size on the screen, the same way the picture is drawn.
 */
private fun pageHolding(context: ViewerOverlayContext, placement: SignaturePlacement): Int? {
    val ppp = context.pixelsPerPoint
    if (ppp <= 0f) return null
    val origin = context.pageOrigin(placement.pageIndex) ?: return null
    val x = origin.x + placement.centreXPt * ppp
    val y = origin.y + placement.centreYPt * ppp
    for (page in 0 until context.pageCount) {
        val pageOrigin = context.pageOrigin(page) ?: continue
        val size = context.pageSize(page) ?: continue
        if (x >= pageOrigin.x && x <= pageOrigin.x + size.width * ppp && y >= pageOrigin.y && y <= pageOrigin.y + size.height * ppp) {
            return page
        }
    }
    return null
}

/** A vector on the screen taken back into a picture turned by [degrees], so it reads in the picture's own up, down, left and right. */
private fun unturned(x: Float, y: Float, degrees: Float): Pair<Float, Float> {
    val radians = Math.toRadians(degrees.toDouble())
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return Pair(x * c + y * s, -x * s + y * c)
}

/** What a gesture needs from the placement's frame on the screen, read when the gesture reports. */
private class PlacedFrame(
    val placement: SignaturePlacement,
    val ppp: Float,
    val pageWidth: Float,
    val pageHeight: Float,
    /** A handle's touch box, in pixels. */
    val touchPx: Float,
    /** The gap between the top edge and the turn knob's touch box, in pixels. */
    val knobGapPx: Float,
)

/** A date stamp's text is this much of its box's height, so it sits inside the box like the Finalize text does. */
private const val STAMP_TEXT_FRACTION = 0.7f
private const val OPAQUE_ALPHA = 0xFF000000.toInt()

private val FRAME_RADIUS = 4.dp
private val FRAME_WIDTH = 1.5.dp
private val HANDLE_TOUCH = 48.dp
private val HANDLE_VISIBLE = 14.dp

/** The size a TalkBack resize step makes the picture, and the distance a TalkBack move step moves it, in points. */
private const val ENLARGE_FACTOR = 1.1f
private const val NUDGE_PT = 10f

/** The angle one TalkBack turn step turns the picture by, in degrees. */
private const val TURN_STEP_DEGREES = 15f

/** The turn knob's touch box starts this far above the picture's top edge. */
private val KNOB_GAP = 4.dp
