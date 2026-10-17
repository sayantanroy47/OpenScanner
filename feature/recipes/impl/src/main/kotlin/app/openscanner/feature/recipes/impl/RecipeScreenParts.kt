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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeProblem

/** The header every recipe screen shares: a back button and the screen's title. */
@Composable
internal fun RecipeHeader(title: String, onBack: () -> Unit, subtitle: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 6.dp, end = 18.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsIconButton(
            icon = OsIcons.Back,
            contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_back),
            onClick = onBack,
        )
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

/** The problems a recipe has, one line each, with a button that clears them. */
@Composable
internal fun ProblemList(problems: List<RecipeProblem>, onDismiss: (() -> Unit)? = null) {
    if (problems.isEmpty()) return
    Column(Modifier.padding(vertical = 8.dp)) {
        problems.forEach { problem ->
            val text = problemText(problem)
            Text(
                text = stringResource(text.resId, *text.args.toTypedArray()),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        onDismiss?.let { OsTextButton(text = stringResource(R.string.os_feature_recipes_impl_dismiss), onClick = it) }
    }
}

/** The label of a step type, or its own text when this build has no name for it. */
@Composable
internal fun stepName(type: String): String = stepLabelRes(type)?.let { stringResource(it) } ?: type

/** The label of a setting, or its key when this build has no name for it. */
@Composable
internal fun settingName(key: String): String = paramLabelRes(key)?.let { stringResource(it) } ?: key

/** The label of one choice of a setting, or its value when this build has no name for it. */
@Composable
internal fun choiceName(value: String): String = choiceLabelRes(value)?.let { stringResource(it) } ?: value
