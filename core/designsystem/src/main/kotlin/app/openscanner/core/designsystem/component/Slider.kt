// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The app's one slider (1.0.1): the track is the progress bar's (the same height, the orb's saffron on the outline tone), and the
 * knob is the saffron with a rim of the accent and a small shadow, as on the PDF page slider.
 *
 * Before it there were three: the editor's sliders took Material's defaults, whose knob has no rim and was hard to see on pale
 * paper once the fill became saffron; the share screen's quality slider was drawn in ink; the page slider drew its own knob.
 *
 * Material's track draws a dot at its far end and leaves a gap round the knob. Neither is drawn here: the dot read as a second
 * knob, and the gap made the track look broken at this height.
 *
 * A caller names the slider and says its value through [modifier]'s semantics, as it did with Material's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OsSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val fill = OsTheme.colors.accentFill
    val rim = OsTheme.colors.accent
    val colors = SliderDefaults.colors(
        thumbColor = fill,
        activeTrackColor = fill,
        inactiveTrackColor = OsTheme.colors.outline,
    )
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        thumb = {
            Box(
                Modifier
                    .size(SLIDER_KNOB)
                    .shadow(elevation = 3.dp, shape = CircleShape)
                    .background(fill, CircleShape)
                    .border(1.dp, rim, CircleShape),
            )
        },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state,
                modifier = Modifier.height(SLIDER_TRACK),
                enabled = enabled,
                colors = colors,
                drawStopIndicator = null,
                thumbTrackGapSize = 0.dp,
            )
        },
    )
}

/** The knob's size: large enough to see and to find under a finger; the slider's own touch target is taller. */
private val SLIDER_KNOB: Dp = 22.dp

/** The track's height, the same as the progress bar's. */
private val SLIDER_TRACK: Dp = 6.dp
