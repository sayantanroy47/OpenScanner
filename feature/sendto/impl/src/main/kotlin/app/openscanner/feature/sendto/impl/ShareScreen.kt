// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.print.PrintAttributes
import android.print.PrintManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.pii.PiiFinding
import app.openscanner.core.domain.pii.PiiKind
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PaperPreset
import java.io.File

/** The format segmented control; unavailable formats are simply absent (FR-SND-001). */
@Composable
internal fun FormatRow(
    selected: ExportFormat,
    isTable: Boolean,
    isEvidence: Boolean,
    onSelect: (ExportFormat) -> Unit,
) {
    val options = if (isEvidence) {
        // Evidence is shared as the signed originals with their record; the other formats are for the pictures (M1 1.23-03).
        listOf(ExportFormat.EVIDENCE, ExportFormat.PDF, ExportFormat.JPG, ExportFormat.ZIP)
    } else if (isTable) {
        // A table is a spreadsheet, CSV, a PDF of the page or its text; the picture formats are for pages.
        listOf(ExportFormat.XLSX, ExportFormat.CSV, ExportFormat.PDF, ExportFormat.TXT)
    } else {
        listOf(
            ExportFormat.PDF,
            ExportFormat.JPG,
            ExportFormat.PNG,
            ExportFormat.ZIP,
            ExportFormat.LONG_IMAGE,
            ExportFormat.TXT,
            // The office documents keep the text and layout of the pages (M5 5.3): the same formats the Convert tool offers.
            ExportFormat.DOCX,
            ExportFormat.PPTX,
            ExportFormat.HTML,
            ExportFormat.MARKDOWN,
            ExportFormat.JSON,
            ExportFormat.EPUB,
        )
    }
    SheetLabel(stringResource(R.string.os_feature_sendto_impl_format_title))
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { format ->
            // No fixed height: the chip keeps its 48 dp touch floor, which a 40 dp height here would undercut.
            OsChip(
                text = stringResource(formatLabelRes(format)),
                onClick = { onSelect(format) },
                selected = format == selected,
            )
        }
    }
}

/**
 * What the board's sheet leaves out but a person sometimes needs (M1 1.11-09, 1.11-10): the paper a PDF is laid on, the JPEG
 * quality when no size ceiling is choosing it, and the name the file gets. Folded away by default, so the sheet stays the board's.
 */
@Composable
internal fun MoreOptions(
    state: ShareUiState,
    onPageSize: (PaperPreset) -> Unit,
    onQuality: (Int) -> Unit,
    onTemplate: (String) -> Unit,
    /**
     * True when the sheet is adjusting a saved place. The queue builds that place's file from its format and size alone, so the paper
     * and the quality would change nothing: they are not offered for it.
     */
    queued: Boolean = false,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { open = !open }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_more_options),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (open) OsIcons.ChevronUp else OsIcons.ChevronDown,
                contentDescription = null,
                tint = OsTheme.colors.inkMuted,
            )
        }
        if (!open) return@Column

        if (!queued && state.format == ExportFormat.PDF) {
            SheetLabel(stringResource(R.string.os_feature_sendto_impl_paper_label))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PAPER_CHOICES.forEach { (preset, label) ->
                    OsChip(
                        text = stringResource(label),
                        onClick = { onPageSize(preset) },
                        selected = state.pageSize == preset,
                        // A PDF keeps its own pages, so no paper size reaches it (ExportDocument.pdfDocumentExport).
                        enabled = !state.isPdfDocument,
                        tone = ChipTone.INK,
                    )
                }
            }
            if (state.isPdfDocument) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_pdf_keeps_pages_and_text),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        if (!queued && state.qualityApplies) {
            // The slider moves locally and commits on release: the export is rebuilt once per decision, not per pixel.
            var quality by remember(state.quality) { mutableFloatStateOf(state.quality.toFloat()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SheetLabel(stringResource(R.string.os_feature_sendto_impl_quality_label))
                Spacer(Modifier.weight(1f))
                Text(
                    text = quality.toInt().toString(),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Slider(
                value = quality,
                onValueChange = { quality = it },
                onValueChangeFinished = { onQuality(quality.toInt()) },
                valueRange = ShareViewModel.MIN_QUALITY.toFloat()..ShareViewModel.MAX_QUALITY.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = OsTheme.colors.ink,
                    activeTrackColor = OsTheme.colors.ink,
                    inactiveTrackColor = OsTheme.colors.outline,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SheetLabel(stringResource(R.string.os_feature_sendto_impl_name_label))
        // The typed text is the source of truth while the person types. A blank field is a stored null, so keying the text on the
        // stored template would refill the default into the field the moment it was cleared.
        var template by remember(state.defaultTemplate) {
            mutableStateOf(state.filenameTemplate ?: state.defaultTemplate)
        }
        LaunchedEffect(state.filenameTemplate) {
            val stored = state.filenameTemplate
            if (stored != null && stored != template) template = stored
        }
        val nameLabel = stringResource(R.string.os_feature_sendto_impl_name_label)
        BasicTextField(
            value = template,
            onValueChange = {
                template = it
                onTemplate(it)
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            modifier = Modifier
                .fillMaxWidth()
                // The field has no label of its own, so it names itself for TalkBack here.
                .semantics { contentDescription = nameLabel }
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TEMPLATE_TOKENS.forEach { token ->
                OsChip(
                    text = token,
                    onClick = {
                        // A word is added after a space, so "{title}" and "{date}" make "Invoice 2026-10-13", not one word.
                        val joiner = if (template.isEmpty() || template.last() in " _-.") "" else " "
                        template = template + joiner + token
                        onTemplate(template)
                    },
                    tone = ChipTone.INK,
                )
            }
        }
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_name_hint),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private val PAPER_CHOICES = listOf(
    PaperPreset.AUTO to R.string.os_feature_sendto_impl_paper_auto,
    PaperPreset.A4 to R.string.os_feature_sendto_impl_paper_a4,
    PaperPreset.LETTER to R.string.os_feature_sendto_impl_paper_letter,
    PaperPreset.LEGAL to R.string.os_feature_sendto_impl_paper_legal,
    PaperPreset.A5 to R.string.os_feature_sendto_impl_paper_a5,
)

/** The template words worth a tap; the rest ({type}, {counter:3}, {date:yyyy}) are typed. */
private val TEMPLATE_TOKENS = listOf("{title}", "{date}", "{time}", "{pages}")

/**
 * The share-safe check (FR-SND-018): the offer that comes before the share button, the list of what a masked copy hides, and
 * the switch that turns the check off. The original is never changed by any of it.
 */
@Composable
internal fun ShareSafeSection(
    state: ShareUiState,
    onUseMasked: () -> Unit,
    onUseOriginal: () -> Unit,
    onToggle: (String) -> Unit,
    onCheck: (Boolean) -> Unit,
) {
    val findings = state.piiFindings
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        if (state.shareSafeOffered) {
            ShareSafeOffer(
                findings = findings,
                title = stringResource(R.string.os_feature_sendto_impl_share_safe_title),
                onUseMasked = onUseMasked,
                onUseOriginal = onUseOriginal,
            )
        } else if (state.maskedCopy) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_note),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            findings.forEach { finding ->
                // A value whose place on the page was not read cannot be painted over: the row says so and is never shown as hidden
                // (R08a-016). One with only some of its boxes can be hidden in part, and says that.
                val nothingToPaint = finding.unmaskable && finding.regions.isEmpty()
                val ending = finding.last4.takeIf { it.isNotEmpty() }
                    ?.let { stringResource(R.string.os_feature_sendto_impl_share_safe_ending, it) }
                val caveat = when {
                    nothingToPaint -> stringResource(R.string.os_feature_sendto_impl_share_safe_unmaskable)
                    finding.unmaskable -> stringResource(R.string.os_feature_sendto_impl_share_safe_partly)
                    else -> null
                }
                OsSwitchRow(
                    title = stringResource(piiKindLabel(finding.kind)),
                    subtitle = listOfNotNull(ending, caveat).joinToString(". ").takeIf { it.isNotEmpty() },
                    checked = !nothingToPaint && finding.id in state.maskedIds,
                    onCheckedChange = { onToggle(finding.id) },
                    enabled = !nothingToPaint,
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_original_action),
                onClick = onUseOriginal,
            )
        } else if (findings.isNotEmpty()) {
            OsTextButton(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_action),
                onClick = onUseMasked,
            )
        }
        OsSwitchRow(
            title = stringResource(R.string.os_feature_sendto_impl_share_safe_check_title),
            // What the check looks for, so a name it does not look for is not taken as checked (A3-015).
            subtitle = stringResource(R.string.os_feature_sendto_impl_share_safe_scope),
            checked = state.shareSafeCheck,
            onCheckedChange = onCheck,
        )
    }
}

/**
 * The offer (FR-SND-018): each finding on its page with its last digits, and the choice that answers it. The numbers themselves are never
 * shown. [onUseMasked] is null where a masked copy cannot be made (a saved place is sent as it is), and then only the original is offered.
 */
@Composable
internal fun ShareSafeOffer(
    findings: List<PiiFinding>,
    title: String,
    onUseMasked: (() -> Unit)?,
    onUseOriginal: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.surface)
            .padding(16.dp),
    ) {
        Text(
            text = title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = pluralStringResource(R.plurals.os_feature_sendto_impl_share_safe_found, findings.size, findings.size),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
        findings.forEach { finding ->
            val ending = finding.last4.takeIf { it.isNotEmpty() }
                ?.let { stringResource(R.string.os_feature_sendto_impl_share_safe_ending, it) }
            val kind = listOfNotNull(stringResource(piiKindLabel(finding.kind)), ending).joinToString(", ")
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_finding, kind, finding.pageIndex + 1),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        // One under the other, each the card's width. Side by side on a phone, "Share a masked copy" broke over three lines into a
        // button twice the height of the one beside it (round 4).
        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            if (onUseMasked != null) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_action),
                    onClick = onUseMasked,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_original_action),
                onClick = onUseOriginal,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The name a person sees for a kind of personal number, as a string resource. Exhaustive over [PiiKind], so a kind added to the
 * detector cannot reach the sheet without its words (A3-015: a postal address is the kind the detector gained with the street pattern).
 */
internal fun piiKindLabel(kind: PiiKind): Int = when (kind) {
    PiiKind.PASSPORT_ZONE -> R.string.os_feature_sendto_impl_share_safe_kind_passport
    PiiKind.CARD_NUMBER -> R.string.os_feature_sendto_impl_share_safe_kind_card
    PiiKind.IBAN -> R.string.os_feature_sendto_impl_share_safe_kind_iban
    PiiKind.AADHAAR -> R.string.os_feature_sendto_impl_share_safe_kind_aadhaar
    PiiKind.US_SSN -> R.string.os_feature_sendto_impl_share_safe_kind_ssn
    PiiKind.INDIAN_PAN -> R.string.os_feature_sendto_impl_share_safe_kind_pan
    PiiKind.EMAIL -> R.string.os_feature_sendto_impl_share_safe_kind_email
    PiiKind.PHONE -> R.string.os_feature_sendto_impl_share_safe_kind_phone
    PiiKind.DATE_OF_BIRTH -> R.string.os_feature_sendto_impl_share_safe_kind_birth
    PiiKind.POSTAL_ADDRESS -> R.string.os_feature_sendto_impl_share_safe_kind_address
}

/** A group's label inside the sheet: the board's 13px, 600, faint ink, sentence case. */
@Composable
internal fun SheetLabel(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
    )
}

/** The page range: "All 12 pages" by default, with a free-text field for "2-5". */
@Composable
internal fun RangeRow(
    state: ShareUiState,
    onText: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_pages_title))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The field stays while it has text. A half-typed "2-" parses as every page, so keying the field on the parsed range
            // would drop it at the dash and the next character would go nowhere.
            if (state.range == app.openscanner.core.domain.export.PageRange.All && state.rangeText.isBlank()) {
                OsChip(
                    text = pluralStringResource(
                        R.plurals.os_feature_sendto_impl_pages_all,
                        state.pageCount,
                        state.pageCount,
                    ),
                    onClick = onClear,
                    selected = true,
                )
                Spacer(Modifier.width(8.dp))
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_pages_choose),
                    onClick = { onText("1") },
                )
            } else {
                androidx.compose.material3.OutlinedTextField(
                    value = state.rangeText,
                    onValueChange = onText,
                    singleLine = true,
                    isError = state.rangeOutside,
                    label = { Text(stringResource(R.string.os_feature_sendto_impl_pages_range_hint)) },
                    modifier = Modifier.width(220.dp),
                )
                Spacer(Modifier.width(8.dp))
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(R.string.os_feature_sendto_impl_pages_all_again),
                    onClick = onClear,
                )
            }
        }
    }
}

/**
 * The board's `Size` row: `Original · Under 1 MB · Under 500 KB · Under 200 KB`.
 *
 * **`Original` is a chip and not an absent value**, which is the whole reason the state stores `null` and
 * renders it as `Original`: a chip row with nothing selected reads as "not chosen yet", and the board's default
 * is a real choice — keep the quality.
 *
 * The chips use [ChipTone.INK], like Search's filters and unlike the format row above them. That is the board's
 * own distinction: `Format` picks *what the file is* and its selected chip takes the accent, while `Size` is a
 * ceiling the user is negotiating with themselves. Two accent-filled chip rows on one sheet would leave neither
 * of them meaning anything.
 */
@Composable
internal fun SizeTargetRow(selected: Long?, onSelect: (Long?) -> Unit) {
    val options = listOf(
        null to R.string.os_feature_sendto_impl_size_original,
        MEGABYTE to R.string.os_feature_sendto_impl_size_under_1mb,
        MEGABYTE / 2 to R.string.os_feature_sendto_impl_size_under_500kb,
        MEGABYTE / 5 to R.string.os_feature_sendto_impl_size_under_200kb,
    )
    Column(Modifier.fillMaxWidth()) {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_size_target_label))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (bytes, label) ->
                OsChip(
                    text = stringResource(label),
                    onClick = { onSelect(bytes) },
                    selected = selected == bytes,
                    tone = ChipTone.INK,
                )
            }
        }
    }
}

/**
 * The presets for the format being exported, and a way to keep the current settings as one (M1 1.11-09, FR-PDF-006).
 *
 * The same chip style as the Size row above it: a preset is a ceiling and a quality negotiated once, and applying one moves
 * the format, the paper, the text layer and the Size row together. Saving asks for a name in the sheet itself, not in a
 * dialog, because the settings being saved are on the screen the person is looking at. A preset of the person's own can be
 * removed while it is the selected one.
 */
@Composable
internal fun PresetRow(
    state: ShareUiState,
    onApply: (String) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val selected = state.presets.firstOrNull { it.id == state.selectedPresetId }
    Column(Modifier.fillMaxWidth()) {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_presets_label))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val context = LocalContext.current
            state.presetsForFormat.forEach { preset ->
                // "Email · ~1.2 MB": what this preset is likely to come to for this document, before it is built (1.11-09).
                val estimate = state.presetEstimates[preset.id]?.let { bytes ->
                    " · ~" + android.text.format.Formatter.formatShortFileSize(context, bytes)
                }.orEmpty()
                OsChip(
                    text = presetName(preset) + estimate,
                    onClick = { onApply(preset.id) },
                    selected = preset.id == state.selectedPresetId,
                    tone = ChipTone.INK,
                )
            }
            OsChip(
                text = stringResource(R.string.os_feature_sendto_impl_preset_save),
                onClick = { naming = !naming },
                selected = naming,
                tone = ChipTone.INK,
            )
            if (selected != null && !selected.isBuiltIn) {
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_preset_delete),
                    onClick = { onDelete(selected.id) },
                    tone = ChipTone.INK,
                )
            }
        }
        if (naming) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_PRESET_NAME) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.os_feature_sendto_impl_preset_name_hint)) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_preset_save_confirm),
                    enabled = name.isNotBlank(),
                    onClick = {
                        onSave(name)
                        name = ""
                        naming = false
                    },
                )
            }
        }
    }
}

@Composable
private fun presetName(preset: ExportPresets.Preset): String = preset.displayName ?: stringResource(
    when (preset.id) {
        "smallest" -> R.string.os_feature_sendto_impl_preset_smallest
        "email_5mb" -> R.string.os_feature_sendto_impl_preset_email_5mb
        "email_10mb" -> R.string.os_feature_sendto_impl_preset_email_10mb
        "print_quality" -> R.string.os_feature_sendto_impl_preset_print_quality
        "images_zip" -> R.string.os_feature_sendto_impl_preset_images_zip
        else -> R.string.os_feature_sendto_impl_preset_searchable_text
    },
)

private const val MAX_PRESET_NAME = 40

/**
 * The estimate card: the size in the board's type scale, and a bar showing how much of the ceiling it uses.
 *
 * The bar is only drawn when there **is** a ceiling, because a bar against no limit has no denominator —
 * drawing a full one beside `Original` would say "at the maximum" about a file with no maximum. The board shows
 * a bar because its own state has `Under 1 MB` selected.
 */
@Composable
internal fun SizeEstimateCard(state: ShareUiState) {
    val context = LocalContext.current
    val label = when {
        state.estimating -> stringResource(R.string.os_feature_sendto_impl_size_estimating)

        state.artifact != null -> android.text.format.Formatter.formatShortFileSize(
            context,
            state.artifact.sizeBytes,
        )

        else -> "-"
    }
    val target = state.sizeTargetBytes
    val bytes = state.artifact?.sizeBytes
    val fraction = if (target != null && bytes != null) {
        (bytes.toFloat() / target).coerceIn(0f, 1f)
    } else {
        null
    }
    // Missed the ceiling. Computed with `bytes` already unwrapped, so the comparison is against a real length
    // rather than a nullable one — the earlier version of this line did not compile, which is the compiler
    // catching exactly the case where "how big is it" has no answer.
    val overTarget = state.artifact?.missedCap == true

    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 8.dp)
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge.tabular(),
            )
            Text(
                text = state.artifact?.takeIf { it.parts > 1 && target != null }?.let { parted ->
                    pluralStringResource(
                        R.plurals.os_feature_sendto_impl_parts_note,
                        parted.parts,
                        parted.parts,
                        android.text.format.Formatter.formatShortFileSize(context, target!!),
                    )
                } ?: stringResource(R.string.os_feature_sendto_impl_estimate_note),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (fraction != null) {
            Spacer(Modifier.width(16.dp))
            Box(
                Modifier
                    .width(96.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(OsTheme.shape.indicator))
                    .background(OsTheme.colors.outline),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(4.dp)
                        .clip(RoundedCornerShape(OsTheme.shape.indicator))
                        // Over the ceiling the bar goes to `error` rather than simply maxing out: a user who
                        // chose 500 KB and got 1.9 MB needs to see that the target was missed, and a bar that
                        // stopped at full would look like it just fitted.
                        .background(
                            if (overTarget) OsTheme.colors.error else OsTheme.colors.ink,
                        ),
                )
            }
        }
    }
}

/** One mebibyte, and the ceilings the board offers are derived from it. */
private const val MEGABYTE = 1024L * 1024L

/**
 * Starts a print job for the PDF at [path] (M1 1.11-11).
 *
 * The framework's own preview and every installed print service do the rest: [PdfPrintAdapter] only streams the file.
 */
internal fun printPdf(context: android.content.Context, path: String, title: String): Boolean {
    val printManager = context.getSystemService(android.content.Context.PRINT_SERVICE) as? PrintManager ?: return false
    val name = title.ifBlank { "OpenScanner" }
    printManager.print(name, PdfPrintAdapter(File(path), name), PrintAttributes.Builder().build())
    return true
}

/** The filename template the sheet resolves; kept so the caller can override it later (FR-SND-001). */
internal val defaultFilenameTemplate: String = FilenameTemplate.DEFAULT

/**
 * The route's document id, as the CreationExtras an assisted ViewModel reads.
 *
 * Built per call rather than remembered, so two documents cannot share an entry. See
 * DocumentScreen.asCreationExtras for the same helper in the document module, and they are deliberately
 * separate rather than shared, because core:ui is the only thing these two modules have in common and
 * a CreationExtras helper there would be a third thing to keep in step.
 */
internal fun DocumentId.asShareCreationExtras(moreDocumentIds: List<DocumentId> = emptyList(), pageId: String? = null): CreationExtras =
    MutableCreationExtras().apply {
        set(ShareViewModel.DOCUMENT_ID, this@asShareCreationExtras)
        set(ShareViewModel.MORE_DOCUMENT_IDS, moreDocumentIds)
        pageId?.let { set(ShareViewModel.PAGE_ID, it) }
    }
