// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.OrbFanState
import app.openscanner.core.designsystem.component.OrbMode
import app.openscanner.core.designsystem.component.OrbModeFan
import app.openscanner.core.designsystem.component.OsDockSlot
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.component.orbFan
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.DockDestination

/*
 * The dock (Milestone R, N2): four stops around the orb, Library · Find · orb · Tools · Settings.
 *
 * It slims on scroll rather than tucking into the orb: the bar goes from [DOCK_BAR_HEIGHT] to [DOCK_BAR_SLIM_HEIGHT] and its labels
 * fade, and every stop stays tappable. Below [DOCK_LABEL_MIN_WIDTH_DP] or at a large text scale the labels drop and each stop keeps
 * its name for TalkBack. The rail is the same four stops and the orb, top to bottom, on a medium or expanded window.
 */

/** The bar's height at rest. */
internal val DOCK_BAR_HEIGHT: Dp = 56.dp

/**
 * The bar's height once a list has scrolled and the dock has slimmed. 52 dp (owner decision A13c-030): the 60 dp stop slots (icon, label
 * and dot) fit inside the glass; at 44 dp they overflowed it by about 2.5 dp top and bottom.
 */
internal val DOCK_BAR_SLIM_HEIGHT: Dp = 52.dp

/** Below this width (dp) the dock drops its labels and each stop keeps its name for TalkBack. */
internal const val DOCK_LABEL_MIN_WIDTH_DP: Float = 360f

/** At or above this text scale the dock drops its labels too. */
internal const val DOCK_LABEL_MAX_FONT_SCALE: Float = 1.5f

/** The gap in the middle of the bar where the orb sits, between the second and the third stop. */
internal val DOCK_ORB_GAP: Dp = 84.dp

/** Whether the dock draws its labels at this width (dp) and text scale. Pure, so the rule is tested without a window. */
internal fun dockLabelsShown(widthDp: Float, fontScale: Float): Boolean =
    widthDp >= DOCK_LABEL_MIN_WIDTH_DP && fontScale < DOCK_LABEL_MAX_FONT_SCALE

/** The stop's icon, in the Fold family (the orb is drawn by [ScanOrb], not here). */
private fun DockDestination.icon(): ImageVector = when (this) {
    DockDestination.LIBRARY -> OsIcons.Library
    DockDestination.FIND -> OsIcons.Search
    DockDestination.SCAN -> OsIcons.Scan
    DockDestination.TOOLS -> OsIcons.Tools
    DockDestination.SETTINGS -> OsIcons.Settings
}

/**
 * The dock over the screens: four stops and the orb in the middle of the bar. [barHeight] and [labelAlpha] are the slim state read
 * from the shell, [tuck] is the orb's fan opening (the bar steps aside while the modes fan out).
 */
@Composable
internal fun Dock(
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    glassState: GlassState,
    barHeight: Dp,
    labelAlpha: Float,
    labelsShown: Boolean,
    tuck: Float,
    fan: OrbFanState,
    modes: List<OrbMode>,
    onPickMode: (OrbMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scanModesLabel = stringResource(R.string.cd_scan_orb_modes)
    val labels = dockLabels()
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = 1f - 0.62f * tuck
                    alpha = 1f - tuck
                }
                // The board masks a round hole out of the middle of the bar, and the orb sits in it rather than on top of the
                // glass. The layer is padded on every side so the bar's shadow is drawn inside it, not cut off at the bar's edge.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawCircle(color = Color.Black, radius = DOCK_NOTCH_RADIUS.toPx(), blendMode = BlendMode.Clear)
                }
                .padding(vertical = 24.dp),
        ) {
            GlassSurface(
                state = glassState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight),
                shape = RoundedCornerShape(OsTheme.shape.dock),
            ) {
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DockStop(DockDestination.LIBRARY, labels, active, onSelect, labelAlpha, labelsShown, Modifier.weight(1f))
                    DockStop(DockDestination.FIND, labels, active, onSelect, labelAlpha, labelsShown, Modifier.weight(1f))
                    Spacer(Modifier.width(DOCK_ORB_GAP))
                    DockStop(DockDestination.TOOLS, labels, active, onSelect, labelAlpha, labelsShown, Modifier.weight(1f))
                    DockStop(DockDestination.SETTINGS, labels, active, onSelect, labelAlpha, labelsShown, Modifier.weight(1f))
                }
            }
        }
        OrbModeFan(
            modes = modes,
            progress = fan.openFraction,
            hovered = fan.hovered,
            glassState = glassState,
        )
        ScanOrb(
            onClick = { onSelect(DockDestination.SCAN) },
            contentDescription = stringResource(R.string.cd_scan_orb),
            size = 76.dp,
            modifier = Modifier
                .osSharedElement(SharedKeys.SCAN_ORB)
                .orbFan(fan, modes, onPickMode)
                // TalkBack reaches the modes as actions on the orb, since a hold-and-slide is not a gesture it can make.
                .semantics {
                    customActions = modes.map { mode ->
                        CustomAccessibilityAction(scanModesLabel.format(mode.label)) {
                            onPickMode(mode)
                            true
                        }
                    }
                },
        )
    }
}

/**
 * The dock as a vertical glass rail on the leading edge of a medium or expanded window (FR-UX-008). It carries the same four stops and
 * the same orb as the bottom dock: the orb sits in a round cut-out in the middle of the bar, two stops above and two below it.
 *
 * A phone on its side has about 300 dp between the status bar and the bottom edge, less than the bar's 352. The bar then stops at the
 * room it has and its stops drop their labels and close up (the names stay with TalkBack), so no stop runs under the status bar or off
 * the bottom edge; before, the bar overflowed both, and "Settings" was cut at the bottom (device pass D5-040).
 */
@Composable
internal fun DockRail(
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    glassState: GlassState,
    labelAlpha: Float,
    labelsShown: Boolean,
    tuck: Float,
    fan: OrbFanState,
    modes: List<OrbMode>,
    onPickMode: (OrbMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scanModesLabel = stringResource(R.string.cd_scan_orb_modes)
    val labels = dockLabels()
    BoxWithConstraints(modifier.width(OsWindowLayout.RailWidth), contentAlignment = Alignment.Center) {
        // Read here: inside the bar's own box below, BoxWithConstraints' maxHeight is not in reach.
        val railHeight = maxHeight
        val short = railHeight < RAIL_BAR_HEIGHT
        val stopModifier = if (short) Modifier.fillMaxWidth().height(RAIL_STOP_SHORT_HEIGHT) else Modifier.fillMaxWidth()
        val stopLabels = labelsShown && !short
        // The bar narrows toward the orb and fades as the fan opens. The orb is not in this box.
        Box(
            Modifier.graphicsLayer {
                scaleY = 1f - 0.62f * tuck
                alpha = 1f - tuck
            },
        ) {
            GlassSurface(
                state = glassState,
                modifier = Modifier
                    .width(RAIL_BAR_WIDTH)
                    .heightIn(max = RAIL_BAR_HEIGHT)
                    .height(railHeight)
                    // The same cut-out as the bottom dock: the layer is offscreen so the clear is drawn through the glass.
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawCircle(color = Color.Black, radius = DOCK_NOTCH_RADIUS.toPx(), blendMode = BlendMode.Clear)
                    },
                shape = RoundedCornerShape(OsTheme.shape.dock),
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(vertical = 14.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DockStop(DockDestination.LIBRARY, labels, active, onSelect, labelAlpha, stopLabels, stopModifier)
                    DockStop(DockDestination.FIND, labels, active, onSelect, labelAlpha, stopLabels, stopModifier)
                    Spacer(Modifier.height(DOCK_ORB_GAP))
                    DockStop(DockDestination.TOOLS, labels, active, onSelect, labelAlpha, stopLabels, stopModifier)
                    DockStop(DockDestination.SETTINGS, labels, active, onSelect, labelAlpha, stopLabels, stopModifier)
                }
            }
        }
        OrbModeFan(
            modes = modes,
            progress = fan.openFraction,
            hovered = fan.hovered,
            glassState = glassState,
        )
        ScanOrb(
            onClick = { onSelect(DockDestination.SCAN) },
            contentDescription = stringResource(R.string.cd_scan_orb),
            size = 76.dp,
            modifier = Modifier
                .osSharedElement(SharedKeys.SCAN_ORB)
                .orbFan(fan, modes, onPickMode)
                .semantics {
                    customActions = modes.map { mode ->
                        CustomAccessibilityAction(scanModesLabel.format(mode.label)) {
                            onPickMode(mode)
                            true
                        }
                    }
                },
        )
    }
}

/** The four stops' names, read once per composition. */
@Composable
private fun dockLabels(): Map<DockDestination, String> = mapOf(
    DockDestination.LIBRARY to stringResource(R.string.nav_library),
    DockDestination.FIND to stringResource(R.string.nav_find),
    DockDestination.TOOLS to stringResource(R.string.nav_tools),
    DockDestination.SETTINGS to stringResource(R.string.nav_settings),
)

/** One stop: its icon, label, and the dot under it while it is the current one. */
@Composable
private fun DockStop(
    destination: DockDestination,
    labels: Map<DockDestination, String>,
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    labelAlpha: Float,
    labelsShown: Boolean,
    modifier: Modifier,
) {
    OsDockSlot(
        label = labels[destination].orEmpty(),
        icon = destination.icon(),
        selected = active == destination,
        onClick = { onSelect(destination) },
        modifier = modifier,
        labelAlpha = labelAlpha,
        showLabel = labelsShown,
    )
}

/** The rail's glass bar: narrower than the rail's column, tall enough for four stops and the orb's cut-out. */
private val RAIL_BAR_WIDTH = 72.dp
private val RAIL_BAR_HEIGHT = 352.dp

/**
 * A stop's height on a rail shorter than [RAIL_BAR_HEIGHT]: the icon and the current dot without the label, still a 48 dp target.
 * Four of them, the orb's gap and the bar's padding come to 304 dp, which a phone on its side has.
 */
private val RAIL_STOP_SHORT_HEIGHT = 48.dp

/** The round cut-out the orb sits in, on both docks. */
private val DOCK_NOTCH_RADIUS = 47.dp
