// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openscanner.core.model.FilterIds

/**
 * The common looks the review offers first as single-tap chips under the page (R.11, R2): Auto, Original, Colour, Gray and B&W.
 * Any other filter the app registers stays reachable by its id, so a filter module is still a module rather than an edit here.
 */
internal val FILTER_CHOICES: List<String> = listOf(
    FilterIds.AUTO,
    FilterIds.ORIGINAL,
    FilterIds.MAGIC_COLOR,
    FilterIds.GRAYSCALE,
    FilterIds.BLACK_AND_WHITE,
)

/** A filter's name as the chips show it: Auto names what it chose for the page ("Auto (B&W)") once a render has said. */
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
