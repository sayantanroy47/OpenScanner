// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.filter.AdjustmentLimits
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.ui.PageThumbnail

/**
 * The filter strip and the adjustment sliders (FR-EDT-004, FR-EDT-005).
 *
 * Two controls in one panel, because they are two answers to the same question - "make this page look
 * right" - and a user who picks a filter and then finds the sliders on another screen has been made to
 * do the work twice.
 *
 * The strip is built from [FilterSpec] values rather than from a hard-coded row of names, which is what
 * makes a filter a module rather than an edit here. Each swatch is the page itself with the filter on it: the view model
 * makes them once per crop, off the main thread, and this panel only draws the files (M1 1.6-06).
 *
 * The sliders are clamped by [AdjustmentLimits], the same object the recipe is clamped by, so the UI
 * cannot produce a value the model would reject.
 */
@Composable
fun EnhancePanel(
    filters: List<FilterSpec>,
    selectedFilterId: String,
    adjustments: Adjustments,
    swatches: Map<String, String>,
    onFilterSelected: (String) -> Unit,
    onAdjustmentsChange: (Adjustments) -> Unit,
    modifier: Modifier = Modifier,
    /** The clean-up operations the page has on, by id, with the parameters each carries (M1 1.17, 1.19). */
    ops: Map<String, Map<String, String>> = emptyMap(),
    onOpChange: (opId: String, parameters: Map<String, String>?) -> Unit = { _, _ -> },
    onErase: () -> Unit = {},
    onBlur: () -> Unit = {},
    /** The page's own thumbnail, shown on a tile until that filter's swatch has been made. */
    placeholder: String? = null,
    /** The rendered page while Auto is its look, so the Auto tile shows what Auto chose rather than the raw capture. */
    autoPreview: String? = null,
    /** The filter Auto picked for the page, named on the Auto tile ("Auto (B&W)", FR-EDT-004). */
    autoChoice: String? = null,
    /** The adjustments and clean-up tools; the board's review shows only the filters, so these wait behind More. */
    showTools: Boolean = true,
) {
    var showAdjustments by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The board's first tile: Auto, the per-page choice the pipeline makes from the page's histogram.
            item(key = FilterIds.AUTO) {
                FilterSwatch(
                    id = FilterIds.AUTO,
                    swatch = swatches[FilterIds.AUTO] ?: autoPreview ?: placeholder,
                    selected = selectedFilterId == FilterIds.AUTO,
                    autoChoice = autoChoice,
                    onClick = { onFilterSelected(FilterIds.AUTO) },
                )
            }
            items(filters, key = { it.id }) { filter ->
                FilterSwatch(
                    id = filter.id,
                    swatch = swatches[filter.id] ?: placeholder,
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

        if (!showTools) return@Column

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

        CleanUpChips(ops = ops, onOpChange = onOpChange, onErase = onErase, onBlur = onBlur)
        ops[RecipeOpIds.DEWARP]?.let { dewarp ->
            CurveControls(parameters = dewarp, onChange = { onOpChange(RecipeOpIds.DEWARP, it) })
        }

        if (showAdjustments) {
            AdjustmentsSliders(adjustments, onAdjustmentsChange)
        }
    }
}

/**
 * One filter's tile, as the board draws it: the page itself with the filter on it (made by the engine the export uses), a
 * small sheet with an ink ring when chosen, and the filter's name under it.
 */
@Composable
private fun FilterSwatch(
    id: String,
    swatch: String?,
    selected: Boolean,
    onClick: () -> Unit,
    autoChoice: String? = null,
) {
    val filterName = filterLabel(id, autoChoice)
    val shape = RoundedCornerShape(10.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .widthIn(min = 60.dp, max = 84.dp)
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = filterName },
    ) {
        Box(
            Modifier
                .size(width = 56.dp, height = 72.dp)
                .border(width = if (selected) 2.dp else 0.dp, color = OsTheme.colors.ink, shape = shape)
                .padding(if (selected) 4.dp else 0.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(OsTheme.colors.field),
        ) {
            PageThumbnail(path = swatch, contentDescription = null, modifier = Modifier.matchParentSize())
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = filterName,
            color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            maxLines = 1,
        )
    }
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

/** A filter's name as the strip shows it: Auto names what it chose for the page ("Auto (B&W)") once a render has said. */
@Composable
internal fun filterLabel(id: String, autoChoice: String?): String =
    if (id == FilterIds.AUTO && autoChoice != null && autoChoice != FilterIds.AUTO) {
        stringResource(R.string.os_feature_editor_impl_filter_auto_chose, stringResource(filterTitle(autoChoice)))
    } else {
        stringResource(filterTitle(id))
    }

/** The label of a filter, from its id; a filter this build has no name for shows a generic one rather than nothing. */
internal fun filterTitle(id: String): Int = when (id) {
    FilterIds.ORIGINAL -> R.string.os_feature_editor_impl_filter_original
    FilterIds.AUTO -> R.string.os_feature_editor_impl_filter_auto
    FilterIds.MAGIC_COLOR -> R.string.os_feature_editor_impl_filter_magic_color
    FilterIds.GRAYSCALE -> R.string.os_feature_editor_impl_filter_grayscale
    FilterIds.BLACK_AND_WHITE -> R.string.os_feature_editor_impl_filter_black_and_white
    FilterIds.LIGHTEN -> R.string.os_feature_editor_impl_filter_lighten
    FilterIds.ECO -> R.string.os_feature_editor_impl_filter_eco
    FilterIds.WHITEBOARD -> R.string.os_feature_editor_impl_filter_whiteboard
    FilterIds.RECEIPT -> R.string.os_feature_editor_impl_filter_receipt
    FilterIds.ID_CARD -> R.string.os_feature_editor_impl_filter_id_card
    else -> R.string.os_feature_editor_impl_filter_other
}

/**
 * The curve of a bowed book page, set by hand (M1 1.17-03): Auto finds the bow of the first and last full line of text; Manual
 * lets the person set how far the top and the bottom bow and where the bow is deepest. Each slider renders when it is let go,
 * because a dewarp is a full pass over the page.
 */
@Composable
private fun CurveControls(parameters: Map<String, String>, onChange: (Map<String, String>) -> Unit) {
    val manual = parameters["mode"] == "manual"
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_curve_auto),
                selected = !manual,
                onClick = { onChange(mapOf("mode" to "auto")) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_curve_manual),
                selected = manual,
                onClick = {
                    onChange(
                        mapOf(
                            "mode" to "manual",
                            "top" to (parameters["top"] ?: "0"),
                            "bottom" to (parameters["bottom"] ?: "0"),
                            "apex" to (parameters["apex"] ?: "0.5"),
                        ),
                    )
                },
            )
        }
        if (!manual) return@Column
        fun set(key: String, value: Float) = onChange(parameters + (key to "%.3f".format(java.util.Locale.ROOT, value)))
        CurveSlider(
            label = stringResource(R.string.os_feature_editor_impl_curve_top),
            value = parameters["top"]?.toFloatOrNull() ?: 0f,
            range = -MAX_BOW..MAX_BOW,
            onCommit = { set("top", it) },
        )
        CurveSlider(
            label = stringResource(R.string.os_feature_editor_impl_curve_bottom),
            value = parameters["bottom"]?.toFloatOrNull() ?: 0f,
            range = -MAX_BOW..MAX_BOW,
            onCommit = { set("bottom", it) },
        )
        CurveSlider(
            label = stringResource(R.string.os_feature_editor_impl_curve_apex),
            value = parameters["apex"]?.toFloatOrNull() ?: 0.5f,
            range = MIN_APEX..MAX_APEX,
            onCommit = { set("apex", it) },
        )
    }
}

@Composable
private fun CurveSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Float) -> Unit,
) {
    var moving by remember(value) { mutableFloatStateOf(value) }
    Text(
        text = label,
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 6.dp),
    )
    Slider(
        value = moving,
        onValueChange = { moving = it },
        onValueChangeFinished = { onCommit(moving) },
        valueRange = range,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The bounds `DewarpOp` accepts: a bow of a fifth of the page's height either way, an apex kept off the edges. */
private const val MAX_BOW = 0.2f
private const val MIN_APEX = 0.15f
private const val MAX_APEX = 0.85f

/**
 * The clean-up tools (M1 1.17, 1.19-02), one chip each, lit while the page has the operation.
 *
 * A chip that is a plain switch toggles its operation. The two that have a choice - which colour to drop, and how to fit the
 * page - step through their choices on each tap and then off, and say which they are on. The eraser opens its own screen.
 */
@Composable
private fun CleanUpChips(
    ops: Map<String, Map<String, String>>,
    onOpChange: (String, Map<String, String>?) -> Unit,
    onErase: () -> Unit,
    onBlur: () -> Unit,
) {
    fun toggle(id: String, on: Map<String, String> = emptyMap()) = onOpChange(id, if (id in ops) null else on)

    val colour = ops[RecipeOpIds.COLOR_DROPOUT]?.get("color")
    val fit = ops[RecipeOpIds.NORMALIZE_PAGE]
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_straighten_lines),
            selected = RecipeOpIds.DEWARP in ops,
            onClick = { toggle(RecipeOpIds.DEWARP, mapOf("mode" to "auto")) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_remove_fingers),
            selected = RecipeOpIds.FINGER_REMOVAL in ops,
            onClick = { toggle(RecipeOpIds.FINGER_REMOVAL) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_restore_faded),
            selected = RecipeOpIds.FADED_RESTORE in ops,
            onClick = { toggle(RecipeOpIds.FADED_RESTORE) },
        )
        OsChip(
            text = when (colour) {
                null -> stringResource(R.string.os_feature_editor_impl_drop_colour)
                else -> stringResource(R.string.os_feature_editor_impl_drop_colour_named, colourName(colour))
            },
            selected = colour != null,
            onClick = {
                // off -> auto -> red -> green -> blue -> off
                val next = COLOUR_CYCLE.getOrNull(COLOUR_CYCLE.indexOf(colour) + 1)
                onOpChange(RecipeOpIds.COLOR_DROPOUT, next?.let { mapOf("color" to it) })
            },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_remove_grid),
            selected = RecipeOpIds.GRID_REMOVAL in ops,
            onClick = { toggle(RecipeOpIds.GRID_REMOVAL) },
        )
        OsChip(
            text = stringResource(
                when {
                    fit == null -> R.string.os_feature_editor_impl_fit_page
                    fit["aspect"] == "a4" -> R.string.os_feature_editor_impl_fit_page_a4
                    else -> R.string.os_feature_editor_impl_fit_page_crop
                },
            ),
            selected = fit != null,
            onClick = {
                // off -> crop to content -> crop and fit an A4 sheet -> off
                when {
                    fit == null -> onOpChange(RecipeOpIds.NORMALIZE_PAGE, mapOf("aspect" to "keep"))
                    fit["aspect"] != "a4" -> onOpChange(RecipeOpIds.NORMALIZE_PAGE, mapOf("aspect" to "a4"))
                    else -> onOpChange(RecipeOpIds.NORMALIZE_PAGE, null)
                }
            },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_erase),
            selected = RecipeOpIds.INPAINT in ops,
            onClick = onErase,
        )
        if (RecipeOpIds.INPAINT in ops) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_undo_all),
                onClick = { onOpChange(RecipeOpIds.INPAINT, null) },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_blur),
            selected = RecipeOpIds.BLUR in ops,
            onClick = onBlur,
        )
        if (RecipeOpIds.BLUR in ops) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_undo_all),
                onClick = { onOpChange(RecipeOpIds.BLUR, null) },
            )
        }
    }
}

private val COLOUR_CYCLE = listOf("auto", "red", "green", "blue")

@Composable
private fun colourName(colour: String): String = stringResource(
    when (colour) {
        "red" -> R.string.os_feature_editor_impl_colour_red
        "green" -> R.string.os_feature_editor_impl_colour_green
        "blue" -> R.string.os_feature_editor_impl_colour_blue
        else -> R.string.os_feature_editor_impl_colour_auto
    },
)
