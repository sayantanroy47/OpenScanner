// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.filter.AdjustmentLimits
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.model.Adjustments

/**
 * The filter strip and the adjustment sliders (FR-EDT-004, FR-EDT-005).
 *
 * Two controls in one panel, because they are two answers to the same question - "make this page look
 * right" - and a user who picks a filter and then finds the sliders on another screen has been made to
 * do the work twice.
 *
 * The strip is built from [FilterSpec] values rather than from a hard-coded row of names, which is what
 * makes a filter a module rather than an edit here. Each swatch is the filter's *tone* drawn as a pair of
 * colours rather than a rendered thumbnail: rendering nine thumbnails would mean nine image passes on
 * every recomposition, and a swatch that says "this one is grey" and "this one is black and white" is
 * what the user is actually choosing between.
 *
 * The sliders are clamped by [AdjustmentLimits], the same object the recipe is clamped by, so the UI
 * cannot produce a value the model would reject.
 */
@Composable
fun EnhancePanel(
    filters: List<FilterSpec>,
    selectedFilterId: String,
    adjustments: Adjustments,
    onFilterSelected: (String) -> Unit,
    onAdjustmentsChange: (Adjustments) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAdjustments by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(filters, key = { it.id }) { filter ->
                FilterSwatch(
                    spec = filter,
                    selected = filter.id == selectedFilterId,
                    onClick = {
                        // Picking a filter applies the adjustments it implies, so a user who chooses
                        // Whiteboard gets the shadow pass the filter is *for* rather than a filter that
                        // looks wrong until they find the sliders.
                        onFilterSelected(filter.id)
                        if (!filter.impliedAdjustments.isDefault) {
                            onAdjustmentsChange(
                                AdjustmentLimits.clamp(filter.impliedAdjustments),
                            )
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsTextButton(
                color = OsTheme.colors.ink,
                text = stringResource(
                    if (showAdjustments) {
                        R.string.os_feature_editor_impl_hide_sliders
                    } else {
                        R.string.os_feature_editor_impl_adjust
                    },
                ),
                onClick = { showAdjustments = !showAdjustments },
            )
            Spacer(Modifier.weight(1f))
            // A control that is visibly "on" is what tells a user their change took effect without them
            // having to open the sliders to check.
            if (!adjustments.isDefault) {
                OsTextButton(
                    color = OsTheme.colors.ink,
                    text = stringResource(R.string.os_feature_editor_impl_reset_adjustments),
                    onClick = { onAdjustmentsChange(Adjustments()) },
                )
            }
        }

        if (showAdjustments) {
            AdjustmentsSliders(adjustments, onAdjustmentsChange)
        }
    }
}

/** One filter's swatch: a two-colour tile that says what the filter does. */
@Composable
private fun FilterSwatch(
    spec: FilterSpec,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val (top, bottom) = swatchColours(spec)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = spec.id }
            .padding(vertical = 4.dp),
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(if (selected) OsTheme.colors.accent else OsTheme.colors.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(top),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .background(bottom),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = spec.id.replace('_', ' '),
            color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

/**
 * The two colours that stand for a filter.
 *
 * A pair rather than a rendered thumbnail: nine image passes on every recomposition would be visible
 * jank, and what a user is choosing between is a direction - "grey", "black and white", "brighter" -
 * which two colours say exactly.
 */
private fun swatchColours(spec: FilterSpec): Pair<Color, Color> = when (spec.tone) {
    app.openscanner.core.domain.filter.Tone.IDENTITY -> Color(0xFFE8E4DC) to Color(0xFF4A4A4A)
    app.openscanner.core.domain.filter.Tone.MAGIC_COLOR -> Color(0xFFFDFCF8) to Color(0xFF3A3A3A)
    app.openscanner.core.domain.filter.Tone.GRAYSCALE -> Color(0xFFD8D8D8) to Color(0xFF5A5A5A)
    app.openscanner.core.domain.filter.Tone.BLACK_AND_WHITE -> Color(0xFFFFFFFF) to Color(0xFF000000)
    app.openscanner.core.domain.filter.Tone.LIGHTEN -> Color(0xFFFFFDF4) to Color(0xFF6A6A6A)
    app.openscanner.core.domain.filter.Tone.ECO -> Color(0xFFEFF3E8) to Color(0xFF46503C)
    app.openscanner.core.domain.filter.Tone.WHITEBOARD -> Color(0xFFFFFFFF) to Color(0xFF2F2F2F)
    app.openscanner.core.domain.filter.Tone.RECEIPT -> Color(0xFFF2EDE2) to Color(0xFF2A2A2A)
    app.openscanner.core.domain.filter.Tone.ID_CARD -> Color(0xFFEAF0FA) to Color(0xFF35406B)
}

/** The three sliders, plus the three switches that are not amounts. */
@Composable
private fun AdjustmentsSliders(
    adjustments: Adjustments,
    onChange: (Adjustments) -> Unit,
) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        AdjustmentSlider(
            label = stringResource(R.string.os_feature_editor_impl_brightness),
            value = adjustments.brightness,
            range = -AdjustmentLimits.BRIGHTNESS..AdjustmentLimits.BRIGHTNESS,
            onChange = { onChange(AdjustmentLimits.clamp(adjustments.copy(brightness = it))) },
        )
        AdjustmentSlider(
            label = stringResource(R.string.os_feature_editor_impl_contrast),
            value = adjustments.contrast,
            range = -AdjustmentLimits.CONTRAST..AdjustmentLimits.CONTRAST,
            onChange = { onChange(AdjustmentLimits.clamp(adjustments.copy(contrast = it))) },
        )
        AdjustmentSlider(
            label = stringResource(R.string.os_feature_editor_impl_detail),
            value = adjustments.detail,
            range = 0f..AdjustmentLimits.DETAIL,
            onChange = { onChange(AdjustmentLimits.clamp(adjustments.copy(detail = it))) },
        )
        // The three passes that are decisions rather than amounts, so they are switches: "remove the
        // book's shadow" is not something a user wants a slider for.
        OsSwitchRow(
            title = stringResource(R.string.os_feature_editor_impl_remove_shadow),
            checked = adjustments.shadowRemoval,
            onCheckedChange = { onChange(adjustments.copy(shadowRemoval = it)) },
        )
        OsSwitchRow(
            title = stringResource(R.string.os_feature_editor_impl_whiten_paper),
            checked = adjustments.paperWhitening,
            onCheckedChange = { onChange(adjustments.copy(paperWhitening = it)) },
        )
        OsSwitchRow(
            title = stringResource(R.string.os_feature_editor_impl_white_balance),
            checked = adjustments.whiteBalance,
            onCheckedChange = { onChange(adjustments.copy(whiteBalance = it)) },
        )
    }
}

/** One slider with its label and its current value, so a user can see what they set. */
@Composable
private fun AdjustmentSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.weight(1f))
            Text(
                // Rounded to a tenth: the value is quantised to a hundredth on the way into the recipe,
                // and a label showing more precision than the model keeps would be a lie.
                text = String.format(java.util.Locale.US, "%+.1f", value),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Slider(
            value = value,
            onValueChange = { onChange(AdjustmentLimits.quantise(it)) },
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
