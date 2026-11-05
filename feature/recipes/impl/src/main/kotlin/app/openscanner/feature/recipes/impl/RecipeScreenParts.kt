// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsBackButton

/** The header the run screens share: the back arrow on the start side and the screen's title (OsScreen v2's one header rule). */
@Composable
internal fun RecipeHeader(title: String, onBack: () -> Unit, subtitle: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 6.dp, end = 18.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsBackButton(onClick = onBack)
        Column {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            subtitle?.let {
                Text(text = it, color = OsTheme.colors.inkFaint, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** The line that says why a document of a run failed, from the reason key the engine and the steps record. */
fun reasonRes(reasonKey: String?): Int = when (reasonKey) {
    "recipe_pdf_unreadable", "recipe_source_unreadable", "recipe_unreadable" -> R.string.os_feature_recipes_impl_reason_unreadable
    "recipe_password_missing" -> R.string.os_feature_recipes_impl_reason_password
    "recipe_protect_failed", "recipe_compress_failed", "recipe_searchable_failed" -> R.string.os_feature_recipes_impl_reason_failed
    "recipe_stamp_failed", "recipe_publish_failed", "recipe_step_failed" -> R.string.os_feature_recipes_impl_reason_failed
    "recipe_ocr_unavailable" -> R.string.os_feature_recipes_impl_reason_ocr
    "recipe_stamp_missing_glyph" -> R.string.os_feature_recipes_impl_reason_glyph
    "recipe_stamp_font_missing" -> R.string.os_feature_recipes_impl_reason_font
    "recipe_send_no_destination", "recipe_send_no_document" -> R.string.os_feature_recipes_impl_reason_send
    "recipe_rename_template", "recipe_rename_empty" -> R.string.os_feature_recipes_impl_reason_rename
    "recipe_compress_settings", "recipe_searchable_settings", "recipe_stamp_settings" -> R.string.os_feature_recipes_impl_reason_settings
    "recipe_unknown_step" -> R.string.os_feature_recipes_impl_reason_unknown_step
    "recipe_work_file_missing" -> R.string.os_feature_recipes_impl_reason_work_missing
    "recipe_folder_missing" -> R.string.os_feature_recipes_impl_reason_folder
    "recipe_no_total" -> R.string.os_feature_recipes_impl_reason_no_total
    "recipe_no_date" -> R.string.os_feature_recipes_impl_reason_no_date
    else -> R.string.os_feature_recipes_impl_reason_other
}
