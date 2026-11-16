// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.documentColorSwatch
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldValue
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.StorageBreakdown
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.processingStateLabel
import app.openscanner.engine.ocr.UnreadScript
import app.openscanner.feature.document.impl.proactive.ProactiveSectionHost
import java.time.LocalDate

/** The three tabs of the pull-up sheet under the pages (Milestone R D2): the page's text, what the document is, and what to do next. */
internal enum class DocumentSheetTab { TEXT, DETAILS, TODO }

/** Material's drag handle over the sheet's content: a 4 dp bar with 22 dp above and below it. */
internal val SHEET_HANDLE: Dp = 48.dp

/**
 * The sheet's content within its peek, above the navigation bar, until the sheet has measured it: the whole tab row (8 + 40 + 8 dp)
 * and 4 dp of air. The rest of the closed sheet lies behind the navigation bar, where the screen draws the sheet's own colour over it
 * (D5-003): a taller peek that showed the Text tab's heading too left the pages too little room on a short window.
 */
internal val SHEET_PEEK_CONTENT: Dp = 60.dp

/** The air between the tab row and the peek's edge. */
private val PEEK_AIR: Dp = 4.dp

/** The most the sheet's tab content grows before it scrolls, so a tall Details page never covers the whole screen. */
private val SHEET_HEIGHT: Dp = 460.dp

/** Above this font scale the three tabs stop sharing the width and scroll instead (the "Largest" system size is 1.3). */
private const val LARGE_FONT_SCALE = 1.3f

/**
 * The pull-up sheet under the pages (Milestone R D2): three tabs, Text, Details and To do. The tabs are the only way in, so the text
 * of a page, what the document is and the proactive panels are one sheet, not three.
 */
@Composable
internal fun DocumentSheet(
    tab: DocumentSheetTab,
    onTab: (DocumentSheetTab) -> Unit,
    documentId: DocumentId,
    document: Document?,
    pageNumber: Int,
    pageText: String?,
    /** Set when the page is in a script the recogniser did not read (round 4, O2): the Text tab says so instead of "no text". */
    unreadScript: UnreadScript? = null,
    /** Opens the reading languages in Settings. */
    onOpenLanguages: () -> Unit = {},
    onCopyText: () -> Unit,
    onReadText: () -> Unit,
    storage: StorageBreakdown?,
    extracted: List<ExtractedField>,
    onOpenPage: (Int) -> Unit,
    customFields: List<CustomFieldDef>,
    customValues: Map<String, CustomFieldValue>,
    onSaveField: (fieldId: String, value: String) -> Unit,
    onClearField: (fieldId: String) -> Unit,
    onColor: (DocumentColor?) -> Unit,
    onFields: () -> Unit,
    onOpenVersions: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    onMessage: (String) -> Unit,
    /**
     * Told the height of the content the closed sheet shows above the navigation bar: the tab row as laid out at the current font size,
     * and its air. The screen adds the drag handle and the bar to make the peek.
     */
    onPeekContent: (Dp) -> Unit = {},
) {
    // The peek is measured, not guessed: at a large font the chips are taller than their 56 dp allowance.
    val density = LocalDensity.current
    var tabRowHeight by remember { mutableIntStateOf(0) }
    LaunchedEffect(tabRowHeight, density) {
        if (tabRowHeight > 0) onPeekContent(with(density) { tabRowHeight.toDp() } + PEEK_AIR)
    }
    // Three equal tabs at normal size. At a large font the labels would break inside their words ("Detai / ls"), so the tabs keep their
    // natural width and the row scrolls sideways instead.
    val largeFont = LocalConfiguration.current.fontScale > LARGE_FONT_SCALE
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { tabRowHeight = it.height }
                .padding(vertical = 8.dp)
                .then(if (largeFont) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_tab_text),
                selected = tab == DocumentSheetTab.TEXT,
                onClick = { onTab(DocumentSheetTab.TEXT) },
                modifier = if (largeFont) Modifier else Modifier.weight(1f),
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_tab_details),
                selected = tab == DocumentSheetTab.DETAILS,
                onClick = { onTab(DocumentSheetTab.DETAILS) },
                modifier = if (largeFont) Modifier else Modifier.weight(1f),
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_tab_todo),
                selected = tab == DocumentSheetTab.TODO,
                onClick = { onTab(DocumentSheetTab.TODO) },
                modifier = if (largeFont) Modifier else Modifier.weight(1f),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = SHEET_HEIGHT)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            when (tab) {
                DocumentSheetTab.TEXT -> {
                    TextPanel(
                        pageNumber = pageNumber,
                        text = pageText,
                        unreadScript = unreadScript,
                        onCopy = onCopyText,
                        onRead = onReadText,
                        onOpenLanguages = onOpenLanguages,
                    )
                }

                DocumentSheetTab.DETAILS -> {
                    document?.let {
                        DetailsContent(
                            document = it,
                            onColor = onColor,
                            onFields = onFields,
                            onOpenVersions = onOpenVersions,
                            extracted = extracted,
                            onOpenPage = onOpenPage,
                            storage = storage,
                            customFields = customFields,
                            customValues = customValues,
                            onSaveField = onSaveField,
                            onClearField = onClearField,
                        )
                    }
                }

                DocumentSheetTab.TODO -> {
                    ProactiveSectionHost(
                        documentId = documentId,
                        onOpenDocument = onOpenDocument,
                        onMessage = onMessage,
                    )
                }
            }
        }
    }
}

/** The page's text, with Copy all, and a way into the page viewer where words can be selected and corrected (M1 1.8-09). */
@Composable
private fun TextPanel(
    pageNumber: Int,
    text: String?,
    unreadScript: UnreadScript?,
    onCopy: () -> Unit,
    onRead: () -> Unit,
    onOpenLanguages: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_text_on_page, pageNumber),
                color = OsTheme.colors.inkFaint,
                style = AppType.sectionHeader,
                modifier = Modifier.weight(1f),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_copy_all),
                onClick = onCopy,
            )
        }
        // A page in a language this phone has no reading for (round 4, O2): what was made of it was nonsense and was not kept, so the
        // tab says which language it seems to be, when that could be told, and opens the reading languages.
        if (unreadScript != null && text.isNullOrBlank()) {
            UnreadScriptNotice(unreadScript, onOpenLanguages)
            return@Column
        }
        Text(
            text = when {
                text == null -> stringResource(R.string.os_feature_document_impl_text_reading)
                text.isBlank() -> stringResource(R.string.os_feature_document_impl_text_none)
                else -> text.trim()
            },
            color = if (text.isNullOrBlank()) OsTheme.colors.inkFaint else OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_text_open),
            onClick = onRead,
        )
    }
}

/** What the Text tab says for a page in a script the recogniser did not read, and the way to its language (round 4, O2). */
@Composable
private fun UnreadScriptNotice(unread: UnreadScript, onOpenLanguages: () -> Unit) {
    val pack = unreadScriptPackRes(unread.script)
    Text(
        text = if (pack == null) {
            stringResource(R.string.os_feature_document_impl_text_unread_script)
        } else {
            stringResource(R.string.os_feature_document_impl_text_unread_script_named, stringResource(pack))
        },
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
    OsTextButton(
        text = stringResource(R.string.os_feature_document_impl_languages_label),
        onClick = onOpenLanguages,
    )
}

/** The name of the language pack that reads [script] (an ISO 15924 code), or null when the script was not told. */
internal fun unreadScriptPackRes(script: String): Int? = when (script) {
    UnreadScript.GREEK -> R.string.os_feature_document_impl_script_greek
    UnreadScript.CJK -> R.string.os_feature_document_impl_script_cjk
    UnreadScript.HANGUL -> R.string.os_feature_document_impl_script_korean
    UnreadScript.CYRILLIC -> R.string.os_feature_document_impl_script_cyrillic
    UnreadScript.ARABIC -> R.string.os_feature_document_impl_script_arabic
    UnreadScript.DEVANAGARI -> R.string.os_feature_document_impl_script_devanagari
    else -> null
}

/**
 * The Details tab (Milestone R D2), in plain words: what it is, how it was scanned, who it is from when that was read, and its size
 * on the phone. A size that is not known is left out rather than shown as nothing. The serial number, the storage breakdown, the
 * barcode and the processing state sit behind Advanced, and the versions are reached from there.
 */
@Composable
internal fun DetailsContent(
    document: Document,
    onColor: (DocumentColor?) -> Unit,
    onFields: () -> Unit = {},
    onOpenVersions: () -> Unit = {},
    /** What was read off the text, with its page (M1 2.3-02). */
    extracted: List<ExtractedField> = emptyList(),
    /** Shows the page a value was read from. */
    onOpenPage: (Int) -> Unit = {},
    /** The document's files by kind, or null while they are being read (M2 6.6, FR-LIB-013). */
    storage: StorageBreakdown? = null,
    /** The custom fields of this document's type, and the values it holds for them (M6 6.1-05). */
    customFields: List<CustomFieldDef> = emptyList(),
    customValues: Map<String, CustomFieldValue> = emptyMap(),
    onSaveField: (fieldId: String, value: String) -> Unit = { _, _ -> },
    onClearField: (fieldId: String) -> Unit = {},
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_what),
            value = pluralStringResource(
                R.plurals.os_feature_document_impl_details_what_pages,
                document.pageCount,
                stringResource(DocumentWords.typeLabelRes(document.docType)),
                document.pageCount,
            ),
        )
        val (date, clock) = DocumentWords.scannedDateAndClock(document.createdAt)
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_scanned),
            value = stringResource(
                R.string.os_feature_document_impl_details_scanned_value,
                stringResource(DocumentWords.howScannedRes(document.sourceMode)),
                date,
                clock,
            ),
        )
        DocumentWords.issuerOrNull(extracted)?.let { issuer ->
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_from),
                value = issuer,
            )
        }
        DocumentWords.knownSizeOrNull(document.sizeBytes)?.let { bytes ->
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_on_phone),
                value = Formatter.formatShortFileSize(context, bytes),
            )
        }
        ColorLabelRow(color = document.color, onColor = onColor)
        // A card and a passport are read into fields (M1 1.14); the row opens what was read.
        val fieldsLabel = when (document.docType) {
            DocumentType.BUSINESS_CARD -> R.string.os_feature_document_impl_contact_details
            DocumentType.PASSPORT -> R.string.os_feature_document_impl_passport_details
            else -> null
        }
        if (fieldsLabel != null) {
            OsTextButton(
                text = stringResource(fieldsLabel),
                onClick = onFields,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
        ExtractedRows(fields = extracted, onOpenPage = onOpenPage)
        CustomFieldsSection(
            fields = customFields,
            values = customValues,
            onSave = onSaveField,
            onClear = onClearField,
        )
        AdvancedDetails(
            document = document,
            storage = storage,
            onOpenVersions = onOpenVersions,
        )
    }
}

/**
 * Advanced (Milestone R W2): the serial number, the barcode, the processing state, the storage breakdown and the versions. The row
 * lists what is inside it, and the first tap opens the list in place.
 */
@Composable
private fun AdvancedDetails(
    document: Document,
    storage: StorageBreakdown?,
    onOpenVersions: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    AdvancedRow(
        inside = listOf(
            stringResource(R.string.os_feature_document_impl_details_asn),
            stringResource(R.string.os_feature_document_impl_details_storage_total),
            stringResource(R.string.os_feature_document_impl_details_storage_history),
        ),
        onClick = { open = !open },
        title = stringResource(R.string.os_feature_document_impl_details_advanced),
    )
    if (!open) return
    document.asn?.let { asn ->
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_asn),
            value = SeparatorReader.asnLabel(asn),
        )
    }
    document.barcode?.let { code ->
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_barcode),
            value = code,
        )
    }
    DetailRow(
        label = stringResource(R.string.os_feature_document_impl_details_status),
        value = document.processingState.processingStateLabel(),
    )
    storage?.let { breakdown ->
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_storage_pages),
            value = Formatter.formatShortFileSize(context, breakdown.originalBytes),
        )
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_storage_renders),
            value = Formatter.formatShortFileSize(context, breakdown.cacheBytes),
        )
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_storage_text),
            value = Formatter.formatShortFileSize(context, breakdown.textBytes),
        )
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_storage_voice),
            value = Formatter.formatShortFileSize(context, breakdown.audioBytes),
        )
        DetailRow(
            label = stringResource(R.string.os_feature_document_impl_details_storage_total),
            value = Formatter.formatShortFileSize(context, breakdown.totalBytes),
        )
    }
    OsTextButton(
        text = stringResource(R.string.os_feature_document_impl_details_storage_history),
        onClick = onOpenVersions,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/**
 * The document's colour label (FR-LIB-002): the five colours and "No colour" as chips, the chosen one marked. A pick applies at once
 * and the notice that follows carries its one undo. Choosing the colour a document already has clears it, as a toggle does.
 */
@Composable
private fun ColorLabelRow(color: DocumentColor?, onColor: (DocumentColor?) -> Unit) {
    Column(
        Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_details_colour),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DocumentColor.entries.forEach { option ->
                OsChip(
                    text = stringResource(DocumentWords.colourLabelRes(option)),
                    swatch = documentColorSwatch(option),
                    selected = color == option,
                    onClick = { onColor(if (color == option) null else option) },
                )
            }
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_color_none),
                selected = color == null,
                onClick = { onColor(null) },
            )
        }
    }
}

/**
 * The date, issuer and title read from the text (M1 2.3-02, FR-AI-004). Each row says where the value was read, with how sure the
 * reader was; a tap shows that page, so the person can check the value against the scan.
 */
@Composable
internal fun ExtractedRows(fields: List<ExtractedField>, onOpenPage: (Int) -> Unit) {
    OsSectionHeader(
        text = stringResource(R.string.os_feature_document_impl_extracted_title),
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
    )
    if (fields.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_extracted_empty),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
    fields.forEach { field ->
        val label = stringResource(
            when (field.field) {
                MetadataField.DATE -> R.string.os_feature_document_impl_extracted_date
                MetadataField.ISSUER -> R.string.os_feature_document_impl_extracted_issuer
                MetadataField.TITLE -> R.string.os_feature_document_impl_extracted_title_field
            },
        )
        // A date is kept as ISO text; one that does not read as a date is shown as it was read, rather than ending the Details tab.
        val value = when (field.field) {
            MetadataField.DATE -> runCatching {
                OsDates.date(LocalDate.parse(field.value))
            }.getOrDefault(field.value)

            else -> field.value
        }
        OsListRow(
            title = value,
            subtitle = stringResource(
                R.string.os_feature_document_impl_extracted_row,
                label,
                field.pageIndex + 1,
                stringResource(DocumentWords.judgementRes(field.confidence)),
            ),
            onClick = { onOpenPage(field.pageIndex) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * One plain row: a label in the list's own style, and its value, which is never a raw id.
 *
 * The label keeps its own width and the value takes what is left and wraps, so a long value never squeezes the label into a column
 * of single letters ("Sc / an / ne / d").
 */
@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}
