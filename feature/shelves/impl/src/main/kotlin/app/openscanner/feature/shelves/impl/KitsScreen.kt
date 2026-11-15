// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Kit
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitTemplate
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osViewModel

/** The size caps a line or a kit can be fitted under, in bytes; null is no cap. Shared by the kits list and a kit. */
internal object KitCaps {
    // Decimal, as forms and Android's own sizes count: 1024-based presets showed as "205 kB" and "2.1 MB" (critique 2026-10-26).
    const val KB: Long = 1000L
    const val MB: Long = 1000L * KB

    /** The presets a person picks from. Each is the most a document may weigh at export. */
    val presets: List<Long?> = listOf(null, 200 * KB, MB, 2 * MB, 5 * MB)

    /** The next preset after [current], wrapping to none after the last: how one tap on a line's cap moves through them. */
    fun next(current: Long?): Long? {
        val index = presets.indexOf(current)
        return presets[(index + 1) % presets.size]
    }

    /** The preset's label: "No limit", or the size in the person's locale. */
    fun label(context: android.content.Context, cap: Long?, noLimit: String): String =
        if (cap == null) noLimit else Formatter.formatShortFileSize(context, cap)
}

/** The application kits (M2 6.6, FR-LIB-017): what the person is applying for, and a new kit from a template or from nothing. */
@Composable
fun KitsScreen(
    onBack: () -> Unit,
    onOpenKit: (KitId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<KitsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    KitsContent(
        state = state,
        onDismissError = { viewModel.onAction(KitsAction.DismissError) },
        onCreate = { name, template, cap -> viewModel.onAction(KitsAction.Create(name, template, cap)) },
        onBack = onBack,
        onOpenKit = onOpenKit,
        modifier = modifier,
    )
}

/** The kits screen's body, given its state as a value, so the screenshot tests draw it without a ViewModel. */
@Composable
internal fun KitsContent(
    state: KitsUiState,
    onCreate: (String, KitTemplate?, Long?) -> Unit,
    onBack: () -> Unit,
    onOpenKit: (KitId) -> Unit,
    modifier: Modifier = Modifier,
    onDismissError: (() -> Unit)? = null,
) {
    // Saved, not remembered: a kit name being typed survives a rotation (library-organise #26).
    var name by rememberSaveable { mutableStateOf("") }
    // Saved with the name, so a rotation does not reset the template or the size limit chosen for the kit being made.
    var template by rememberSaveable { mutableStateOf<KitTemplate?>(null) }
    var pendingAdd by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.added) {
        val sent = pendingAdd ?: return@LaunchedEffect
        if (name == sent) name = ""
        pendingAdd = null
    }

    var cap by rememberSaveable { mutableStateOf<Long?>(null) }
    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_shelves_impl_kits_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_shelves_impl_kits_subtitle),
    ) { contentModifier ->
        // One list: the form, the empty note and the kits scroll together, so a large font cannot push the kits off the screen.
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed, onDismiss = onDismissError) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                NewKitForm(
                    name = name,
                    onName = { name = it },
                    template = template,
                    onTemplate = { template = it },
                    cap = cap,
                    onCap = { cap = it },
                    canCreate = name.isNotBlank(),
                    onCreate = {
                        pendingAdd = name
                        onCreate(name, template, cap)
                    },
                )
            }
            if (state.loaded && state.kits.isEmpty()) {
                item {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_shelves_impl_kits_empty_title),
                        message = stringResource(R.string.os_feature_shelves_impl_kits_empty_message),
                        icon = OsIcons.Pages,
                    )
                }
            }
            items(state.kits, key = { it.id.value }) { kit ->
                KitRow(kit = kit, onClick = { onOpenKit(kit.id) })
            }
        }
    }
}

@Composable
private fun NewKitForm(
    name: String,
    onName: (String) -> Unit,
    template: KitTemplate?,
    onTemplate: (KitTemplate?) -> Unit,
    cap: Long?,
    onCap: (Long?) -> Unit,
    canCreate: Boolean,
    onCreate: () -> Unit,
) {
    val context = LocalContext.current
    val noTemplate = stringResource(R.string.os_feature_shelves_impl_kit_template_none)
    val noLimit = stringResource(R.string.os_feature_shelves_impl_kit_cap_none)
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            label = { Text(stringResource(R.string.os_feature_shelves_impl_kit_name_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.os_feature_shelves_impl_kit_template_heading),
            style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
            color = OsTheme.colors.inkMuted,
        )
        // Chips wrap to a new line rather than squeezing a label until it breaks mid-word ("Identi / ty check").
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OsChip(text = noTemplate, selected = template == null, onClick = { onTemplate(null) })
            KitTemplate.entries.forEach { option ->
                OsChip(
                    text = stringResource(kitTemplateLabel(option)),
                    selected = template == option,
                    onClick = { onTemplate(option) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.os_feature_shelves_impl_kit_cap_heading),
            style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
            color = OsTheme.colors.inkMuted,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KitCaps.presets.forEach { preset ->
                OsChip(
                    text = KitCaps.label(context, preset, noLimit),
                    selected = cap == preset,
                    onClick = { onCap(preset) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_shelves_impl_kit_create),
            enabled = canCreate,
            onClick = onCreate,
        )
    }
}

@Composable
private fun KitRow(kit: Kit, onClick: () -> Unit) {
    val progress = stringResource(R.string.os_feature_shelves_impl_kit_progress, kit.filledCount, kit.itemCount)
    OsListRow(
        title = kit.name,
        subtitle = progress,
        leading = OsIcons.Pages,
        onClick = onClick,
    )
}

/** The name a template is given on screen. */
internal fun kitTemplateLabel(template: KitTemplate): Int = when (template) {
    KitTemplate.PASSPORT -> R.string.os_feature_shelves_impl_kit_template_passport
    KitTemplate.VISA -> R.string.os_feature_shelves_impl_kit_template_visa
    KitTemplate.KYC -> R.string.os_feature_shelves_impl_kit_template_kyc
    KitTemplate.ADMISSION -> R.string.os_feature_shelves_impl_kit_template_admission
    KitTemplate.LOAN -> R.string.os_feature_shelves_impl_kit_template_loan
}

/** The name a checklist line of a template is given on screen. */
internal fun kitItemLabel(key: String): Int = when (key) {
    "passport_photo" -> R.string.os_feature_shelves_impl_kit_item_passport_photo
    "passport_bio_page" -> R.string.os_feature_shelves_impl_kit_item_passport_bio_page
    "passport_old" -> R.string.os_feature_shelves_impl_kit_item_passport_old
    "proof_of_address" -> R.string.os_feature_shelves_impl_kit_item_proof_of_address
    "visa_form" -> R.string.os_feature_shelves_impl_kit_item_visa_form
    "visa_photo" -> R.string.os_feature_shelves_impl_kit_item_visa_photo
    "bank_statement" -> R.string.os_feature_shelves_impl_kit_item_bank_statement
    "travel_itinerary" -> R.string.os_feature_shelves_impl_kit_item_travel_itinerary
    "identity_document" -> R.string.os_feature_shelves_impl_kit_item_identity_document
    "tax_id" -> R.string.os_feature_shelves_impl_kit_item_tax_id
    "selfie_photo" -> R.string.os_feature_shelves_impl_kit_item_selfie_photo
    "transcript" -> R.string.os_feature_shelves_impl_kit_item_transcript
    "reference_letter" -> R.string.os_feature_shelves_impl_kit_item_reference_letter
    "statement_of_purpose" -> R.string.os_feature_shelves_impl_kit_item_statement_of_purpose
    "payslip" -> R.string.os_feature_shelves_impl_kit_item_payslip
    else -> R.string.os_feature_shelves_impl_kit_item_custom
}
