// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.osFocusRing
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import java.util.Locale

/*
 * The Advanced convention (the redesign's W2): every screen keeps the three or four choices most people need in front,
 * and one row called "Advanced", **always the last row of its group**, holds the rest. Its subtitle lists what is inside
 * in plain words ("Archive format, password, 4 more"), so the person knows before opening it. Inside, each control
 * leads with a plain name and keeps the term people search for in brackets ("Archive format (PDF/A)"), and one link
 * goes back to the usual choices. Nothing is cut: expert controls move behind Advanced.
 */

/**
 * What an Advanced row's subtitle lists, worked out from the names of the controls inside. Pure, so the rule is
 * tested on the JVM:
 *
 * - no names: no subtitle;
 * - one, two or three names: all of them ("Archive format, password, sharpness");
 * - four or more: the first two and how many more ("Archive format, password, 4 more").
 *
 * The names are given as they read **inside a sentence** ("password", "file name pattern"); the first one is
 * capitalised for the start of the line in the person's [Locale]. Blank names are skipped.
 */
sealed interface AdvancedSummary {
    /** Nothing inside to name. */
    data object Empty : AdvancedSummary

    /** Every name, one to three of them. */
    data class Names(val names: List<String>) : AdvancedSummary

    /** The first two names and how many more there are (two or more). */
    data class NamesAndMore(val first: String, val second: String, val more: Int) : AdvancedSummary

    companion object {
        /** The most names a subtitle lists before it says "N more". */
        const val MAX_LISTED: Int = 3

        fun of(names: List<String>, locale: Locale = Locale.getDefault()): AdvancedSummary {
            val clean = names.map(String::trim).filter(String::isNotEmpty)
            if (clean.isEmpty()) return Empty
            val shown = clean.mapIndexed { index, name ->
                if (index == 0) name.replaceFirstChar { it.titlecase(locale) } else name
            }
            return if (shown.size <= MAX_LISTED) {
                Names(shown)
            } else {
                NamesAndMore(first = shown[0], second = shown[1], more = shown.size - 2)
            }
        }
    }
}

/** The subtitle line for [names] ("Archive format, password, 4 more"), or null when there is nothing inside. */
@Composable
fun advancedSummaryText(names: List<String>): String? {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    return when (val summary = remember(names, locale) { AdvancedSummary.of(names, locale) }) {
        AdvancedSummary.Empty -> null

        is AdvancedSummary.Names -> when (summary.names.size) {
            1 -> summary.names[0]

            2 -> stringResource(R.string.os_core_ui_advanced_summary_two, summary.names[0], summary.names[1])

            else -> stringResource(
                R.string.os_core_ui_advanced_summary_three,
                summary.names[0],
                summary.names[1],
                summary.names[2],
            )
        }

        is AdvancedSummary.NamesAndMore -> pluralStringResource(
            R.plurals.os_core_ui_advanced_summary_more,
            summary.more,
            summary.first,
            summary.second,
            summary.more,
        )
    }
}

/**
 * The Advanced row: always **the last row of its group**, with the same icon (Fold sliders) and chevron on every
 * screen, titled "Advanced" and subtitled with what is inside, built from [inside] (see [AdvancedSummary]).
 *
 * @param inside the plain names of the controls behind it, as they read mid-sentence: `listOf("archive format",
 *   "password", "sharpness", "text layer", "hidden details", "file name pattern")`.
 * @param onClick opens the Advanced page ([AdvancedScreen]) or, on a workbench, the sheet's Advanced state.
 */
@Composable
fun AdvancedRow(
    inside: List<String>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.os_core_ui_advanced),
) {
    OsListRow(
        title = title,
        subtitle = advancedSummaryText(inside),
        leading = OsIcons.Sliders,
        trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * "Plain name (searchable term)", the label convention inside Advanced: "Sharpness (300 DPI)". The whole string comes
 * from one resource, so a translation can move the brackets; [term] is null when the plain name is the only name.
 * Settings search indexes this text, so "DPI" finds Sharpness.
 */
@Composable
fun advancedLabel(name: String, term: String?): String =
    if (term.isNullOrBlank()) name else stringResource(R.string.os_core_ui_advanced_term, name, term)

/**
 * A control inside Advanced: the plain [name] in ink with the bracketed [term] after it in faint ink, a [description]
 * line saying what it does in the person's words ("A stricter PDF some offices ask for"), and the control in
 * [trailing] (a switch, a chevron). The whole row is the target when [onClick] is given.
 */
@Composable
fun AdvancedOptionRow(
    name: String,
    modifier: Modifier = Modifier,
    term: String? = null,
    description: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val label = advancedLabel(name, term)
    val faint = OsTheme.colors.inkFaint
    val styled = remember(label, name, faint) { styleTerm(label, name, SpanStyle(color = faint)) }
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .then(if (onClick != null) Modifier.osFocusRing(interaction, RoundedCornerShape(OsTheme.shape.row)) else Modifier)
            .padding(horizontal = OsSpacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = styled, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
            if (description != null) {
                Text(
                    text = description,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(OsSpacing.sm))
            trailing()
        }
    }
}

/**
 * The Advanced page: the back arrow and "Advanced" (or [title]), an [intro] saying what the page is for and that the
 * usual choices are already set ("For sharing Invoice March. The usual choices are already set; change them only if a
 * place asks for something specific."), the controls on one card ([content], usually [AdvancedOptionRow]s with
 * `OsDivider`s between them), and "Back to the usual choices" at the foot, which [onBackToUsual] answers by putting
 * every control here back to its default.
 */
@Composable
fun AdvancedScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.os_core_ui_advanced),
    intro: String? = null,
    onBackToUsual: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    OsScreen(title = title, onBack = onBack, modifier = modifier, titleStyle = MaterialTheme.typography.headlineSmall) { inner ->
        Column(
            inner
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = OsSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
        ) {
            if (intro != null) {
                Text(
                    text = intro,
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = OsSpacing.xxs),
                )
            }
            val shape = RoundedCornerShape(OsTheme.shape.row)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(OsTheme.colors.card)
                    .border(1.dp, OsTheme.colors.outline, shape),
                content = content,
            )
            if (onBackToUsual != null) {
                OsTextButton(
                    text = stringResource(R.string.os_core_ui_advanced_back_to_usual),
                    onClick = onBackToUsual,
                )
            }
            Spacer(Modifier.height(OsSpacing.xl))
        }
    }
}

/** [label] with everything after [name] (the bracketed term, wherever a translation put it) in [termStyle]. */
internal fun styleTerm(label: String, name: String, termStyle: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(label)
    val start = label.indexOf(name)
    if (start >= 0 && start + name.length < label.length) {
        addStyle(termStyle, start + name.length, label.length)
    } else if (start > 0) {
        addStyle(termStyle, 0, start)
    }
}
