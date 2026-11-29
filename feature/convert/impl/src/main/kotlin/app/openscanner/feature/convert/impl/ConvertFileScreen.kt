// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.navigation.FlowToPdfRoute
import app.openscanner.core.navigation.ImagesToPdfRoute
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.PdfToOfficeRoute
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.rememberWorkbenchSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One converter that takes a picked file: its name and one line, and the screen it opens with the file already chosen. */
internal data class FileConverter(val titleRes: Int, val subtitleRes: Int, val route: NavKey)

/**
 * The converters that take a file of [kind], each opened with the file [uri]. A PDF has three (pictures, a document, archival images);
 * a picture makes a PDF; a text, book or comic is read by its own converter. A file of another kind has none.
 */
internal fun convertersFor(kind: ConvertFileKind, uri: String): List<FileConverter> = when (kind) {
    ConvertFileKind.PDF -> listOf(
        FileConverter(
            R.string.os_feature_convert_impl_tool_pdf_to_images_title,
            R.string.os_feature_convert_impl_tool_pdf_to_images_subtitle,
            PdfToImagesRoute(pickedUri = uri),
        ),
        FileConverter(
            R.string.os_feature_convert_impl_tool_pdf_to_office_title,
            R.string.os_feature_convert_impl_tool_pdf_to_office_subtitle,
            PdfToOfficeRoute(pickedUri = uri),
        ),
        FileConverter(
            R.string.os_feature_convert_impl_tool_archival_title,
            R.string.os_feature_convert_impl_tool_archival_subtitle,
            ArchivalImagesRoute(pickedUri = uri),
        ),
    )

    ConvertFileKind.IMAGE -> listOf(
        FileConverter(
            R.string.os_feature_convert_impl_tool_images_to_pdf_title,
            R.string.os_feature_convert_impl_tool_images_to_pdf_subtitle,
            ImagesToPdfRoute(pickedUri = uri),
        ),
    )

    ConvertFileKind.UNSUPPORTED -> emptyList()

    else -> kind.flow?.let { flow ->
        listOf(FileConverter(titleOf(flow), subtitleOf(flow), FlowToPdfRoute(flow, pickedUri = uri)))
    }.orEmpty()
}

/**
 * "Convert a file" (R.6 gap, R.14b): one picker for any file. Once a file is picked, its type decides which converters are offered,
 * and choosing one opens that converter with the file already chosen. "From a link" opens the web-page converter instead.
 *
 * The picked file's name and type are read here, from the content resolver, when the person picks it; the converter copies the file in
 * when it opens, while the picker's grant still holds.
 */
@Composable
fun ConvertFileScreen(
    onBack: () -> Unit,
    onOpen: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var pickedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedMime by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // The provider is asked for the name and type off the main thread, since a cloud provider may be slow to answer. The file is shown
            // once both are known, so the converters offered are never those of a file with no name yet.
            scope.launch {
                val (name, mime) = withContext(Dispatchers.IO) { displayNameOf(resolver, uri) to resolver.getType(uri) }
                pickedName = name
                pickedMime = mime
                pickedUri = uri.toString()
            }
        }
    }
    val uri = pickedUri
    val kind = ConvertFileKind.of(pickedName, pickedMime)
    val converters = if (uri == null) emptyList() else convertersFor(kind, uri)

    OsWorkbench(
        title = stringResource(R.string.os_feature_convert_impl_file_title),
        meta = stringResource(R.string.os_feature_convert_impl_file_subtitle),
        onBack = onBack,
        primaryLabel = stringResource(R.string.os_feature_convert_impl_file_choose),
        onPrimary = { picker.launch(arrayOf("*/*")) },
        primaryIcon = OsIcons.Page,
        page = {
            when {
                uri == null -> ConvertDeskPage(title = stringResource(R.string.os_feature_convert_impl_file_desk_empty))

                kind == ConvertFileKind.UNSUPPORTED -> ConvertDeskPage(
                    title = pickedName ?: stringResource(R.string.os_feature_convert_impl_file_title),
                    detail = stringResource(R.string.os_feature_convert_impl_file_unsupported),
                )

                kind == ConvertFileKind.OFFICE -> ConvertDeskPage(
                    title = pickedName ?: stringResource(R.string.os_feature_convert_impl_file_title),
                    detail = stringResource(R.string.os_feature_convert_impl_file_office_detail),
                )

                else -> ConvertDeskPage(title = pickedName ?: stringResource(R.string.os_feature_convert_impl_file_title))
            }
        },
        options = {
            // The app does not read Office files (A5-010): an Office app opens the file, and the person prints it to PDF there.
            if (uri != null && kind == ConvertFileKind.OFFICE) {
                OsListRow(
                    title = stringResource(R.string.os_feature_convert_impl_file_open_office),
                    subtitle = stringResource(R.string.os_feature_convert_impl_file_open_office_note),
                    leading = OsIcons.Page,
                    onClick = { openInOfficeApp(context, uri.toUri(), pickedMime) },
                )
            }
            if (converters.isNotEmpty()) {
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_file_turn_into))
                converters.forEach { converter ->
                    OsListRow(
                        title = stringResource(converter.titleRes),
                        subtitle = stringResource(converter.subtitleRes),
                        onClick = { onOpen(converter.route) },
                    )
                }
            }
            OsListRow(
                title = stringResource(R.string.os_feature_convert_impl_file_from_link),
                subtitle = stringResource(R.string.os_feature_convert_impl_file_link_note),
                leading = OsIcons.Share,
                onClick = { onOpen(FlowToPdfRoute(FlowKind.WEB)) },
            )
        },
        sheetState = rememberWorkbenchSheetState(),
        modifier = modifier,
    )
}

/**
 * Opens the picked Office file in an app that can read it, through the system's chooser, with read access granted to the file. A device
 * with no such app shows nothing: the chooser is not started, and the file stays where it was.
 */
private fun openInOfficeApp(context: Context, uri: Uri, mime: String?) {
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime ?: "*/*")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(view, null)) }
}

/** The name a document provider gives [uri], or the last part of the address when it gives none. */
private fun displayNameOf(resolver: ContentResolver, uri: Uri): String? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment
