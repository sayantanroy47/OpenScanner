// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSlider
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.filter.AdjustmentLimits
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.RecipeOpIds

/** The three tabs of the Adjust sheet (R.11, R2). */
private enum class AdjustTab { LIGHT, PAPER, CLEANUP }

/**
 * Adjust (R.11, R2): one sheet with three tabs in place of the long panel under the page. **Light** holds the sliders; **Paper**
 * holds the switches that are decisions rather than amounts, the curve of a book page, the fit and the paper the page is saved
 * onto; **Clean-up** holds the tools that take something off the page. Reset page sits at the foot with "Use on all N pages",
 * which hands this look to every page behind one undo (FR-EDT-006).
 */
@Composable
internal fun AdjustSheet(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onErase: () -> Unit,
    onBlur: () -> Unit,
    onDismiss: () -> Unit,
    /** Told the sheet's height in pixels whenever it changes, so the screen can keep the page in view above it. */
    onHeight: (Int) -> Unit = {},
) {
    var tab by remember { mutableStateOf(AdjustTab.LIGHT) }
    // The tabs stay put and only the tab's controls scroll, so the sheet does not scroll as a whole.
    // No scrim, and the screen moves the page up above the sheet: the sliders change the page, so the page has to be seen, in its
    // own colours, while they move. Under the scrim a tall page showed a dimmed top edge and a wide one nothing at all (1.0.1).
    OsBottomSheet(
        onDismiss = onDismiss,
        modifier = Modifier.onSizeChanged { onHeight(it.height) },
        title = stringResource(R.string.os_feature_editor_impl_adjust),
        scrollable = false,
        scrim = false,
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_tab_light),
                selected = tab == AdjustTab.LIGHT,
                onClick = { tab = AdjustTab.LIGHT },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_tab_paper),
                selected = tab == AdjustTab.PAPER,
                onClick = { tab = AdjustTab.PAPER },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_tab_cleanup),
                selected = tab == AdjustTab.CLEANUP,
                onClick = { tab = AdjustTab.CLEANUP },
            )
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            when (tab) {
                AdjustTab.LIGHT -> LightTab(state.adjustments, onAction)
                AdjustTab.PAPER -> PaperTab(state, onAction)
                AdjustTab.CLEANUP -> CleanUpTab(state, onAction, onErase, onBlur)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OsTextButton(
                text = stringResource(R.string.os_feature_editor_impl_reset_page),
                color = OsTheme.colors.ink,
                onClick = { onAction(ReviewAction.ResetPage) },
            )
        }
        if (state.pageCount > 1) {
            OsSecondaryButton(
                text = pluralStringResource(
                    R.plurals.os_feature_editor_impl_apply_to_all,
                    state.pageCount,
                    state.pageCount,
                ),
                modifier = Modifier.fillMaxWidth(),
                onClick = { onAction(ReviewAction.ApplyLookToAll) },
            )
        }
    }
}

/** The sliders: brightness, contrast and detail, each showing the value the person set (FR-EDT-005). */
@Composable
private fun LightTab(adjustments: Adjustments, onAction: (ReviewAction) -> Unit) {
    AdjustmentSlider(
        label = stringResource(R.string.os_feature_editor_impl_brightness),
        value = adjustments.brightness,
        range = -AdjustmentLimits.BRIGHTNESS..AdjustmentLimits.BRIGHTNESS,
        onChange = { onAction(ReviewAction.SetAdjustments(AdjustmentLimits.clamp(adjustments.copy(brightness = it)))) },
    )
    AdjustmentSlider(
        label = stringResource(R.string.os_feature_editor_impl_contrast),
        value = adjustments.contrast,
        range = -AdjustmentLimits.CONTRAST..AdjustmentLimits.CONTRAST,
        onChange = { onAction(ReviewAction.SetAdjustments(AdjustmentLimits.clamp(adjustments.copy(contrast = it)))) },
    )
    AdjustmentSlider(
        label = stringResource(R.string.os_feature_editor_impl_detail),
        value = adjustments.detail,
        range = 0f..AdjustmentLimits.DETAIL,
        onChange = { onAction(ReviewAction.SetAdjustments(AdjustmentLimits.clamp(adjustments.copy(detail = it)))) },
    )
}

/**
 * Paper: the three passes that are decisions rather than amounts, the fit, the curve of a bowed page, and the paper size. The curve
 * is the same operation as Straighten lines in Clean-up; choosing either chip of the curve puts the operation on.
 */
@Composable
private fun PaperTab(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    val adjustments = state.adjustments
    OsSwitchRow(
        title = stringResource(R.string.os_feature_editor_impl_remove_shadow),
        checked = adjustments.shadowRemoval,
        onCheckedChange = { onAction(ReviewAction.SetAdjustments(adjustments.copy(shadowRemoval = it))) },
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_editor_impl_whiten_paper),
        checked = adjustments.paperWhitening,
        onCheckedChange = { onAction(ReviewAction.SetAdjustments(adjustments.copy(paperWhitening = it))) },
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_editor_impl_white_balance),
        checked = adjustments.whiteBalance,
        onCheckedChange = { onAction(ReviewAction.SetAdjustments(adjustments.copy(whiteBalance = it))) },
    )
    Spacer(Modifier.height(8.dp))
    CurveControls(
        parameters = state.ops[RecipeOpIds.DEWARP].orEmpty(),
        on = RecipeOpIds.DEWARP in state.ops,
        onChange = { onAction(ReviewAction.SetOpParameters(RecipeOpIds.DEWARP, it)) },
    )
    Spacer(Modifier.height(8.dp))
    FitChip(state, onAction)
    Spacer(Modifier.height(12.dp))
    PaperChoices(
        current = state.currentPage?.recipe?.pageSize ?: PageSize(),
        onPick = { onAction(ReviewAction.SetPaper(it)) },
    )
}

/** The clean-up tools (M1 1.17, 1.19-02), one chip each, lit while the page has the operation. Erase and Blur open their own screens. */
@Composable
private fun CleanUpTab(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onErase: () -> Unit,
    onBlur: () -> Unit,
) {
    val ops = state.ops
    val colour = ops[RecipeOpIds.COLOR_DROPOUT]?.get("color")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_straighten_lines),
            selected = RecipeOpIds.DEWARP in ops,
            onClick = { onAction(ReviewAction.SetOp(RecipeOpIds.DEWARP, enabled = RecipeOpIds.DEWARP !in ops)) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_remove_fingers),
            selected = RecipeOpIds.FINGER_REMOVAL in ops,
            onClick = { onAction(ReviewAction.SetOp(RecipeOpIds.FINGER_REMOVAL, enabled = RecipeOpIds.FINGER_REMOVAL !in ops)) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_restore_faded),
            selected = RecipeOpIds.FADED_RESTORE in ops,
            onClick = { onAction(ReviewAction.SetOp(RecipeOpIds.FADED_RESTORE, enabled = RecipeOpIds.FADED_RESTORE !in ops)) },
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = when (colour) {
                null -> stringResource(R.string.os_feature_editor_impl_drop_colour)
                else -> stringResource(R.string.os_feature_editor_impl_drop_colour_named, colourName(colour))
            },
            selected = colour != null,
            onClick = {
                // off -> auto -> red -> green -> blue -> off
                val next = COLOUR_CYCLE.getOrNull(COLOUR_CYCLE.indexOf(colour) + 1)
                onAction(
                    ReviewAction.SetOpParameters(
                        RecipeOpIds.COLOR_DROPOUT,
                        next?.let { mapOf("color" to it) },
                    ),
                )
            },
        )
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_remove_grid),
            selected = RecipeOpIds.GRID_REMOVAL in ops,
            onClick = { onAction(ReviewAction.SetOp(RecipeOpIds.GRID_REMOVAL, enabled = RecipeOpIds.GRID_REMOVAL !in ops)) },
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_erase),
            selected = RecipeOpIds.INPAINT in ops,
            onClick = onErase,
        )
        if (RecipeOpIds.INPAINT in ops) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_undo_all),
                onClick = { onAction(ReviewAction.SetOpParameters(RecipeOpIds.INPAINT, null)) },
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
                onClick = { onAction(ReviewAction.SetOpParameters(RecipeOpIds.BLUR, null)) },
            )
        }
    }
}

/** One slider with its label and its current value, so a person can see what they set. */
@Composable
private fun AdjustmentSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = sliderValueLabel(value, bipolar = range.start < 0f),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        val shown = sliderValueLabel(value, bipolar = range.start < 0f)
        OsSlider(
            value = value,
            onValueChange = { onChange(AdjustmentLimits.quantise(it)) },
            valueRange = range,
            // TalkBack names the slider and says its value; without this it read only a bare percentage with no name.
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                stateDescription = shown
            },
        )
    }
}

/**
 * What a slider's value reads as, the same way on every slider (R.fixA1): the neutral value reads "0" wherever it sits, at the
 * centre of a slider that goes both ways (brightness, contrast) or at the start of one that only adds (detail). Away from it, a
 * two-way slider says which way ("+0.3", "-0.3") and a one-way slider says how much ("0.3").
 *
 * Rounded to a tenth: the value is quantised to a hundredth on the way into the recipe, and a label showing more precision than
 * the model keeps would be a lie. A value that rounds to nothing reads "0", never "+0.0" or "-0.0".
 */
internal fun sliderValueLabel(value: Float, bipolar: Boolean): String {
    val tenths = kotlin.math.round(value * TENTHS).toInt()
    if (tenths == 0) return "0"
    val shown = tenths / TENTHS
    return String.format(java.util.Locale.US, if (bipolar) "%+.1f" else "%.1f", shown)
}

private const val TENTHS = 10f

/**
 * The fit of the page (M1 1.17, normalise): off, crop to its content, or crop and fit an A4 sheet, one tap each in turn.
 */
@Composable
private fun FitChip(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    val fit = state.ops[RecipeOpIds.NORMALIZE_PAGE]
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
                fit == null -> onAction(ReviewAction.SetOpParameters(RecipeOpIds.NORMALIZE_PAGE, mapOf("aspect" to "keep")))
                fit["aspect"] != "a4" -> onAction(ReviewAction.SetOpParameters(RecipeOpIds.NORMALIZE_PAGE, mapOf("aspect" to "a4")))
                else -> onAction(ReviewAction.SetOpParameters(RecipeOpIds.NORMALIZE_PAGE, null))
            }
        },
    )
}

/**
 * The curve of a bowed book page, set by hand (M1 1.17-03): Auto finds the bow of the first and last full line of text; Manual
 * lets the person set how far the top and the bottom bow and where the bow is deepest. Each slider renders when it is let go,
 * because a dewarp is a full pass over the page.
 */
@Composable
private fun CurveControls(
    parameters: Map<String, String>,
    on: Boolean,
    onChange: (Map<String, String>?) -> Unit,
) {
    val manual = parameters["mode"] == "manual"
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_curve_auto),
                selected = on && !manual,
                onClick = { onChange(mapOf("mode" to "auto")) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_curve_manual),
                selected = on && manual,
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
        if (!on || !manual) return@Column
        fun set(key: String, value: Float) {
            onChange(parameters + (key to "%.3f".format(java.util.Locale.ROOT, value)))
        }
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
    OsSlider(
        value = moving,
        onValueChange = { moving = it },
        onValueChangeFinished = { onCommit(moving) },
        valueRange = range,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label
            stateDescription = "%.2f".format(java.util.Locale.ROOT, moving)
        },
    )
}

/** The paper the page is saved onto (FR-EDT-006): the presets, and a size the person types. */
@Composable
private fun PaperChoices(current: PageSize, onPick: (PageSize) -> Unit) {
    var customOpen by remember { mutableStateOf(current.preset == PaperPreset.CUSTOM) }
    Text(
        text = stringResource(R.string.os_feature_editor_impl_paper),
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.titleSmall,
    )
    Spacer(Modifier.height(6.dp))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val presets = listOf(
            PaperPreset.AUTO to R.string.os_feature_editor_impl_paper_auto,
            PaperPreset.A4 to R.string.os_feature_editor_impl_paper_a4,
            PaperPreset.A5 to R.string.os_feature_editor_impl_paper_a5,
            PaperPreset.LETTER to R.string.os_feature_editor_impl_paper_letter,
            PaperPreset.LEGAL to R.string.os_feature_editor_impl_paper_legal,
            PaperPreset.ID1 to R.string.os_feature_editor_impl_paper_id1,
        )
        presets.forEach { (preset, label) ->
            OsChip(
                text = stringResource(label),
                selected = current.preset == preset && !customOpen,
                onClick = {
                    customOpen = false
                    onPick(current.copy(preset = preset))
                },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_paper_custom),
            selected = customOpen,
            onClick = { customOpen = true },
        )
    }
    if (customOpen) {
        CustomPaper(current = current, onApply = onPick)
    }
}

@Composable
private fun CustomPaper(current: PageSize, onApply: (PageSize) -> Unit) {
    var widthText by remember { mutableStateOf(millimetres(current.customWidthMm)) }
    var heightText by remember { mutableStateOf(millimetres(current.customHeightMm)) }
    val width = widthText.toFloatOrNull()
    val height = heightText.toFloatOrNull()
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        MillimetreField(value = widthText, label = stringResource(R.string.os_feature_editor_impl_width_mm)) { widthText = it }
        Spacer(Modifier.size(8.dp))
        MillimetreField(value = heightText, label = stringResource(R.string.os_feature_editor_impl_height_mm)) { heightText = it }
        Spacer(Modifier.size(8.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_editor_impl_apply),
            enabled = width != null && height != null && width > 0f && height > 0f,
            onClick = {
                onApply(
                    current.copy(
                        preset = PaperPreset.CUSTOM,
                        customWidthMm = width ?: 0f,
                        customHeightMm = height ?: 0f,
                    ),
                )
            },
        )
    }
}

@Composable
private fun MillimetreField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it.isDigit() || it == '.' }.take(MAX_MM_DIGITS)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal),
        // A width only: the field takes the height its label and text need, which a fixed 64 dp cut off at a large font size.
        modifier = Modifier.width(104.dp),
    )
}

/** A size in millimetres as the text field starts out: blank until the person has typed one. */
private fun millimetres(value: Float): String = value.takeIf { it > 0f }?.toInt()?.toString().orEmpty()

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

/** The bounds `DewarpOp` accepts: a bow of a fifth of the page's height either way, an apex kept off the edges. */
private const val MAX_BOW = 0.2f
private const val MIN_APEX = 0.15f
private const val MAX_APEX = 0.85f
private const val MAX_MM_DIGITS = 6
