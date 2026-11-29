// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.PdfReadingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.openscanner.feature.viewer.impl.R as ViewerR

private val SHEET_SHAPE = RoundedCornerShape(28.dp)
private val SHEET_INSET = 12.dp
private val FIELD_SHAPE = RoundedCornerShape(16.dp)
// From the design system, which carries Mona Sans: a style with no family here drew these sheets in the system face.
private val SHEET_TITLE = AppType.sheetTitle
private val SHEET_BODY = AppType.sheetBody.copy(textAlign = TextAlign.Start)

/** The reading panel: the colours the pages are drawn in, and whether the screen stays on (M3 3.2, FR-VWR-006). */
@Composable
fun ReadingPanel(
    theme: PdfReadingTheme,
    keepAwake: Boolean,
    passwordRemembered: Boolean,
    onAction: (PdfViewerAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_theme_paper),
                selected = theme == PdfReadingTheme.PAPER,
                onClick = { onAction(PdfViewerAction.Theme(PdfReadingTheme.PAPER)) },
            )
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_theme_night),
                selected = theme == PdfReadingTheme.NIGHT,
                onClick = { onAction(PdfViewerAction.Theme(PdfReadingTheme.NIGHT)) },
            )
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_theme_sepia),
                selected = theme == PdfReadingTheme.SEPIA,
                onClick = { onAction(PdfViewerAction.Theme(PdfReadingTheme.SEPIA)) },
            )
        }
        OsSwitchRow(
            title = stringResource(ViewerR.string.os_feature_viewer_impl_keep_awake),
            checked = keepAwake,
            onCheckedChange = { onAction(PdfViewerAction.KeepAwake(it)) },
            subtitle = stringResource(ViewerR.string.os_feature_viewer_impl_keep_awake_hint),
            modifier = Modifier.padding(top = 12.dp),
        )
        if (passwordRemembered) {
            // Offered only when a password is kept for this file; forgetting it makes the next visit ask again.
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_password_saved),
                    style = SHEET_BODY,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.weight(1f),
                )
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_password_forget),
                    onClick = { onAction(PdfViewerAction.ForgetPassword) },
                )
            }
        }
    }
}

/**
 * The bar under a text selection: copy, share, the whole line, and clearing it. It takes the place of the page controls while
 * text is selected.
 */
@Composable
fun SelectionBar(
    selection: TextSelectionUi,
    glass: GlassState,
    onAction: (PdfViewerAction) -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(SHEET_INSET),
        shape = SHEET_SHAPE,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Copy,
                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_selection_copy),
                onClick = { onCopy(selection.text) },
            )
            OsIconButton(
                icon = OsIcons.Share,
                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_selection_share),
                onClick = { onShare(selection.text) },
            )
            OsIconButton(
                icon = OsIcons.ListView,
                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_selection_line),
                onClick = { onAction(PdfViewerAction.SelectLine) },
            )
            OsIconButton(
                icon = OsIcons.More,
                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_selection_more),
                onClick = onMore,
            )
            Spacer(modifier = Modifier.weight(1f))
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_selection_clear),
                onClick = { onAction(PdfViewerAction.ClearSelection) },
            )
        }
    }
}

/**
 * The question for a protected PDF: the password, whether to remember it, and a way back. Shown in place of the pages.
 * [PasswordPrompt.refused] says the last password was not accepted.
 */
@Composable
fun PasswordSheet(
    prompt: PasswordPrompt,
    glass: GlassState,
    onSubmit: (password: String, remember: Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Not saved with the screen: a typed password would otherwise sit in the saved-state bundle, and survive the process.
    var password by remember { mutableStateOf("") }
    var remember by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val submit = {
        focus.clearFocus()
        onSubmit(password, remember)
    }
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        GlassSurface(
            state = glass,
            modifier = Modifier.fillMaxWidth().padding(SHEET_INSET),
            shape = SHEET_SHAPE,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_password_title),
                    style = SHEET_TITLE,
                    color = OsTheme.colors.ink,
                )
                Text(
                    text = stringResource(
                        if (prompt.refused) {
                            ViewerR.string.os_feature_viewer_impl_password_refused
                        } else {
                            ViewerR.string.os_feature_viewer_impl_password_message
                        },
                    ),
                    style = SHEET_BODY,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
                val passwordFieldName = stringResource(ViewerR.string.os_feature_viewer_impl_password_field)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp)
                        .background(OsTheme.colors.field, FIELD_SHAPE)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (password.isEmpty()) {
                        Text(
                            text = passwordFieldName,
                            style = SHEET_BODY,
                            color = OsTheme.colors.inkMuted,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        textStyle = SHEET_BODY.copy(color = OsTheme.colors.ink),
                        cursorBrush = SolidColor(OsTheme.colors.accent),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (password.isNotEmpty()) submit() }),
                        decorationBox = { innerTextField -> NamedFieldDecoration(passwordFieldName, innerTextField) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OsSwitchRow(
                    title = stringResource(ViewerR.string.os_feature_viewer_impl_password_remember),
                    checked = remember,
                    onCheckedChange = { remember = it },
                    subtitle = stringResource(ViewerR.string.os_feature_viewer_impl_password_remember_hint),
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OsTextButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_back),
                        onClick = onBack,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OsPrimaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_password_open),
                        onClick = submit,
                        enabled = password.isNotEmpty(),
                    )
                }
            }
        }
    }
}

/**
 * The apps the selected text can go to (define, translate and the rest), each by the label it gives itself. Nothing is computed
 * here: the chosen app does the work and OpenScanner only hands the text over, read-only.
 */
@Composable
fun TextActionsPanel(text: String) {
    val context = LocalContext.current
    // The apps are asked for off the composition: the package manager answers slowly for some installs, and the panel draws without them.
    val asked by produceState<List<TextHandler>?>(initialValue = null, text) {
        value = withContext(Dispatchers.IO) { TextHandoff.handlers(context.packageManager, text) }
    }
    val handlers = asked.orEmpty()
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_text_actions_hint),
            style = SHEET_BODY,
            color = OsTheme.colors.inkMuted,
        )
        if (asked != null && handlers.isEmpty()) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_text_actions_none),
                style = SHEET_BODY,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        handlers.forEach { handler ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClick = {
                            if (!TextHandoff.launch(context, handler, text)) {
                                Toast.makeText(context, ViewerR.string.os_feature_viewer_impl_text_actions_gone, Toast.LENGTH_LONG).show()
                            }
                        },
                    )
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = handler.label,
                    style = SHEET_TITLE,
                    color = OsTheme.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** The selected text on the clipboard, under the app's own label. */
fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Hands the selected text to the system share sheet, which lists the apps the person can send it to. */
fun shareText(context: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
