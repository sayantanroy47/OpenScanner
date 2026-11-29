// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * What Text grab found, as lines to pick from (M1 1.15-01).
 *
 * Tapping a line selects it; Copy and Share act on the selected lines, or on all of them when none is selected, so the
 * common case - take the lot - is one tap after the picture. Nothing here touches the library.
 */
@Composable
internal fun TextGrabSheet(
    state: TextGrabState,
    glass: GlassState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actions: TextGrabActions = TextGrabActions(LocalContext.current),
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS),
        tierOverride = GlassTier.FROSTED,
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.os_feature_camera_impl_textgrab_title),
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
            when (state) {
                TextGrabState.None -> {
                    Unit
                }

                TextGrabState.Reading -> {
                    Message(stringResource(R.string.os_feature_camera_impl_textgrab_reading))
                }

                TextGrabState.Unavailable -> {
                    Message(stringResource(R.string.os_feature_camera_impl_textgrab_unavailable))
                }

                is TextGrabState.Failed -> {
                    Message(stringResource(R.string.os_feature_camera_impl_textgrab_failed))
                }

                is TextGrabState.Lines -> {
                    if (state.lines.isEmpty()) {
                        Message(stringResource(R.string.os_feature_camera_impl_textgrab_none))
                    } else {
                        LineList(state.lines, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.onGlass,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .padding(vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun LineList(lines: List<String>, actions: TextGrabActions) {
    val picked = remember(lines) { List(lines.size) { false }.toMutableStateList() }
    var done by remember(lines) { mutableStateOf<TextGrabDone?>(null) }

    fun chosen(): String {
        val selection = lines.filterIndexed { i, _ -> picked[i] }
        return (selection.ifEmpty { lines }).joinToString("\n")
    }

    LazyColumn(Modifier.heightIn(max = LIST_MAX_HEIGHT)) {
        itemsIndexed(lines) { index, line ->
            Text(
                text = line,
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { picked[index] = !picked[index] }
                    .semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(picked[index])
                    }
                    // A one-line row is at least 48 dp tall, the smallest touch target the app allows. Padding alone made it 46
                    // (the line is 22 dp), which the accessibility checks found.
                    .heightIn(min = 48.dp)
                    .padding(vertical = 12.dp),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_textgrab_select_all),
            onClick = { for (i in picked.indices) picked[i] = true },
        )
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_textgrab_copy),
            onClick = { done = if (actions.copy(chosen())) TextGrabDone.COPIED else TextGrabDone.COPY_FAILED },
        )
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_textgrab_share),
            onClick = { done = if (actions.share(chosen())) TextGrabDone.SHARED else TextGrabDone.FAILED },
        )
    }
    done?.let { outcome ->
        Message(
            stringResource(
                when (outcome) {
                    TextGrabDone.COPIED -> R.string.os_feature_camera_impl_textgrab_copied
                    TextGrabDone.SHARED -> R.string.os_feature_camera_impl_textgrab_shared
                    TextGrabDone.COPY_FAILED -> R.string.os_feature_camera_impl_textgrab_copy_failed
                    TextGrabDone.FAILED -> R.string.os_feature_camera_impl_textgrab_no_app
                },
            ),
        )
    }
}

private enum class TextGrabDone { COPIED, SHARED, FAILED, COPY_FAILED }

/** Puts text on the clipboard or hands it to the share sheet. */
internal class TextGrabActions(private val context: Context) {
    fun copy(text: String): Boolean = runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val label = context.getString(R.string.os_feature_camera_impl_textgrab_title)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        true
    }.getOrDefault(false)

    fun share(text: String): Boolean = runCatching {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

private val SHEET_RADIUS = 24.dp
private val LIST_MAX_HEIGHT = 240.dp
private const val MUTED_ALPHA = 0.7f
