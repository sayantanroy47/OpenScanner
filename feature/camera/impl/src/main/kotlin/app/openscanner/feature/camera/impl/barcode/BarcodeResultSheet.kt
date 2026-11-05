// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.barcode.BarcodeContent
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.barcode.WifiSecurity
import app.openscanner.feature.camera.impl.R

/**
 * What a code says and what can be done about it (FR-CAP-019, M1 1.7-08).
 *
 * The sheet states the code's kind and content first and offers actions after, because the person decides what to do
 * once they have read it. Two rules are kept here rather than left to the runner:
 *
 * - **A link is never opened without being shown.** Tapping Open shows the host and the whole address with a
 *   confirm and a cancel; only the confirm leaves the app.
 * - **A payment request has no action but Copy**, and says it is shown only (see [actionsFor]).
 *
 * When the device has no app to take an action (no calendar, no mail client), the sheet says so in place; an action that
 * silently did nothing would look like a broken button.
 */
@Composable
internal fun BarcodeResultSheet(
    value: BarcodeValue,
    glass: GlassState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    runner: BarcodeActionRunner = BarcodeActionRunner(LocalContext.current),
) {
    val content = value.content
    val actions = remember(content) { actionsFor(content) }
    var pending by remember(value) { mutableStateOf<BarcodeAction?>(null) }
    var failed by remember(value) { mutableStateOf(false) }
    var copied by remember(value) { mutableStateOf(false) }

    fun perform(action: BarcodeAction) {
        failed = !runner.run(action)
        copied = !failed && (action is BarcodeAction.Copy || action is BarcodeAction.CopyPassword)
    }

    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS),
        tierOverride = GlassTier.FROSTED,
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = value.symbology.label,
                    color = OsTheme.colors.onGlass.copy(alpha = MUTED_ALPHA),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                    onClick = onDismiss,
                    tint = OsTheme.colors.onGlass,
                )
            }
            Describe(content)
            Spacer(Modifier.height(10.dp))

            val confirming = pending
            if (confirming is BarcodeAction.OpenUrl) {
                ConfirmOpen(
                    action = confirming,
                    onConfirm = {
                        pending = null
                        perform(confirming)
                    },
                    onCancel = { pending = null },
                )
            } else {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    actions.forEach { action ->
                        OsChip(
                            text = labelOf(action),
                            onClick = { if (action.needsConfirmation) pending = action else perform(action) },
                        )
                    }
                }
            }
            if (failed || copied) {
                Text(
                    text = stringResource(
                        if (failed) {
                            R.string.os_feature_camera_impl_barcode_no_app
                        } else {
                            R.string.os_feature_camera_impl_barcode_copied
                        },
                    ),
                    color = OsTheme.colors.onGlass.copy(alpha = MUTED_ALPHA),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** The link as the person must see it before it is opened: where it goes, then every character of it. */
@Composable
private fun ConfirmOpen(action: BarcodeAction.OpenUrl, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Column {
        Text(
            text = stringResource(R.string.os_feature_camera_impl_barcode_open_question, action.host),
            color = OsTheme.colors.onGlass,
            style = MaterialTheme.typography.titleSmall,
        )
        // A look-alike host is spelled out where the person decides, too (A1c-023).
        spelledHostOf(action.host)?.let { spelled ->
            Text(
                text = stringResource(R.string.os_feature_camera_impl_barcode_host_spelled, spelled),
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Every character of the address, scrolled rather than cut: the part a clipped line hid could be the real host.
        Text(
            text = action.url,
            color = OsTheme.colors.onGlass.copy(alpha = MUTED_ALPHA),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .heightIn(max = MAX_URL_HEIGHT)
                .verticalScroll(rememberScrollState()),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsTextButton(
                text = stringResource(R.string.os_feature_camera_impl_barcode_open_confirm),
                onClick = onConfirm,
                color = OsTheme.colors.onGlass,
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onCancel,
                color = OsTheme.colors.onGlass,
            )
        }
    }
}

@Composable
private fun Describe(content: BarcodeContent) {
    when (content) {
        is BarcodeContent.Url -> {
            val host = browserHostOf(content)
            Headline(host)
            // A host whose letters are not what they look like is spelled out under it (A1c-023).
            spelledHostOf(host)?.let { Detail(stringResource(R.string.os_feature_camera_impl_barcode_host_spelled, it)) }
            Detail(content.url)
        }

        is BarcodeContent.WiFi -> {
            Headline(stringResource(R.string.os_feature_camera_impl_barcode_wifi, content.ssid))
            Detail(
                stringResource(
                    R.string.os_feature_camera_impl_barcode_wifi_security,
                    stringResource(wifiSecurityRes(content.security)),
                ),
            )
        }

        is BarcodeContent.Contact -> {
            val fallback = stringResource(R.string.os_feature_camera_impl_barcode_contact)
            Headline(content.name ?: content.organisation ?: fallback)
            (
                listOfNotNull(content.organisation.takeIf { content.name != null }, content.title) + content.phones +
                    content.emails
            )
                .forEach { Detail(it) }
        }

        is BarcodeContent.Email -> {
            Headline(content.address)
            content.subject?.let { Detail(it) }
        }

        is BarcodeContent.Phone -> {
            Headline(content.number)
        }

        is BarcodeContent.Sms -> {
            Headline(content.number)
            content.body?.let { Detail(it) }
        }

        is BarcodeContent.Geo -> {
            Headline(content.label ?: stringResource(R.string.os_feature_camera_impl_barcode_place))
            Detail("%.5f, %.5f".format(java.util.Locale.US, content.latitude, content.longitude))
        }

        is BarcodeContent.CalendarEvent -> {
            Headline(content.summary ?: stringResource(R.string.os_feature_camera_impl_barcode_event))
            val local = java.time.ZoneId.systemDefault()
            val start = IcalTime.display(content.start, local, IcalTime.zoneOf(content.startZone) ?: local)
            listOfNotNull(start, content.location).forEach { Detail(it) }
        }

        is BarcodeContent.Payment -> {
            Headline(stringResource(R.string.os_feature_camera_impl_barcode_payment))
            Detail(content.destination)
            // What the request asks for, before anyone copies the payee (A1c-019).
            content.amount?.let { Detail(stringResource(R.string.os_feature_camera_impl_barcode_payment_amount, it)) }
            Detail(stringResource(R.string.os_feature_camera_impl_barcode_payment_note))
        }

        is BarcodeContent.Product -> {
            Headline(content.code)
        }

        is BarcodeContent.Text -> {
            Headline(content.raw, maxLines = MAX_TEXT_LINES)
        }
    }
}

/** The plain words a Wi-Fi code's security is named by (A1c-027): never the enum's own name. */
internal fun wifiSecurityRes(security: WifiSecurity): Int = when (security) {
    WifiSecurity.OPEN -> R.string.os_feature_camera_impl_barcode_security_open
    WifiSecurity.WEP -> R.string.os_feature_camera_impl_barcode_security_wep
    WifiSecurity.WPA -> R.string.os_feature_camera_impl_barcode_security_wpa
    WifiSecurity.WPA3 -> R.string.os_feature_camera_impl_barcode_security_wpa3
}

@Composable
private fun Headline(text: String, maxLines: Int = 2) {
    Text(
        text = text,
        color = OsTheme.colors.onGlass,
        style = MaterialTheme.typography.titleMedium,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Detail(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.onGlass.copy(alpha = MUTED_ALPHA),
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun labelOf(action: BarcodeAction): String = stringResource(
    when (action) {
        is BarcodeAction.OpenUrl -> R.string.os_feature_camera_impl_barcode_action_open
        is BarcodeAction.JoinWifi -> R.string.os_feature_camera_impl_barcode_action_join
        is BarcodeAction.CopyPassword -> R.string.os_feature_camera_impl_barcode_action_copy_password
        is BarcodeAction.AddContact -> R.string.os_feature_camera_impl_barcode_action_contact
        is BarcodeAction.ComposeEmail -> R.string.os_feature_camera_impl_barcode_action_email
        is BarcodeAction.Dial -> R.string.os_feature_camera_impl_barcode_action_call
        is BarcodeAction.SendSms -> R.string.os_feature_camera_impl_barcode_action_sms
        is BarcodeAction.ShowOnMap -> R.string.os_feature_camera_impl_barcode_action_map
        is BarcodeAction.AddEvent -> R.string.os_feature_camera_impl_barcode_action_event
        is BarcodeAction.Copy -> R.string.os_feature_camera_impl_barcode_action_copy
        is BarcodeAction.Share -> R.string.os_feature_camera_impl_barcode_action_share
    },
)

private val SHEET_RADIUS = 28.dp
private const val MUTED_ALPHA = 0.7f

/** The tallest the address in the open-link question grows before it scrolls. */
private val MAX_URL_HEIGHT = 120.dp
private const val MAX_TEXT_LINES = 6
