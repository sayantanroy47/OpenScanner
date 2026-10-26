// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.CameraChrome
import app.openscanner.core.designsystem.component.OsTextButton

/**
 * The book modes' page counter (M1 1.7-04): the page numbers of the spread about to be taken, "pp. 34-35", counted from the
 * page the person says the first spread starts on. Each spread is two pages, so the counter moves on by two a shot.
 */
internal object BookCounter {
    /** The first and last page of the next spread, when the first spread started on [startPage] and [pagesTaken] are in. */
    fun nextSpread(startPage: Int, pagesTaken: Int): Pair<Int, Int> {
        val first = startPage + (pagesTaken / 2) * 2
        return first to first + 1
    }

    /** The start page as typed, or null when it is not a page number. */
    fun parse(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_PAGE }

    const val MAX_PAGE = 9999
}

/**
 * Where the person types the page the next spread starts on. It is drawn in the camera's own chrome, opaque, so the mode
 * strip and the shutter under it do not show through (the camera uses no glass).
 */
@Composable
internal fun BookStartSheet(
    startPage: Int,
    onSet: (Int) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val field = rememberTextFieldState(startPage.toString())
    val shape = RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CameraChrome.sheet)
            .border(1.dp, CameraChrome.rim, shape)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_camera_impl_book_start_title),
            color = CameraChrome.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        OutlinedTextField(
            state = field,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = CameraChrome.ink),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Set is offered only for a page number the counter can use: an empty field, 0 or a number past MAX_PAGE
            // would otherwise press with no effect and no message.
            val page = BookCounter.parse(field.text.toString())
            OsTextButton(
                text = stringResource(R.string.os_feature_camera_impl_book_start_set),
                onClick = { page?.let(onSet) },
                enabled = page != null,
                color = CameraChrome.ink,
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onCancel,
                color = CameraChrome.ink,
            )
        }
    }
}

private val SHEET_RADIUS = 24.dp
