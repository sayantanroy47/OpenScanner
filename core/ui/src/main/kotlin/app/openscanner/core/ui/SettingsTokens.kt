// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.findAllIn
import java.util.Locale

/*
 * Naming tokens as labelled chips (Milestone R, R.13b). A name or email template is stored with braces ("{title} {date}"), which
 * the naming and export code read. The editors show each known token as one labelled chip ("Title", "Date") and never the braces, and
 * a backspace removes a whole chip rather than half of one. This file holds the pure part (parse, format, repair) and the two
 * composables the editors use: [TemplateTokenField] and [TemplateTokenChips].
 */

/** One token an editor offers: its [name] as the template spells it (without braces), and the [label] its chip shows. */
data class TemplateTokenChoice(val name: String, val label: String)

/** Pure rules for a template's tokens. A known token is "{name}" or "{name:argument}"; any other braces stay plain text. */
object TemplateTokens {
    /** One piece of a template: plain text, or a known token, with its full [raw] text (braces and argument included). */
    sealed interface Piece {
        val raw: String

        data class Text(override val raw: String) : Piece

        data class Token(val name: String, override val raw: String) : Piece
    }

    private val BRACED = Regex("""\{([^{}]+)\}""")

    /**
     * Splits [template] into pieces. Only braces around one of [names] become tokens (compared without case, with any ":argument"
     * dropped); the rest is text. [format] of the result is [template] exactly, for every input.
     */
    fun parse(template: String, names: Collection<String>): List<Piece> {
        val known = names.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val pieces = ArrayList<Piece>()
        var last = 0
        for (match in BRACED.findAllIn(template)) {
            val name = match.groupValues[1].substringBefore(':').lowercase(Locale.ROOT)
            if (name !in known) continue
            if (match.range.first > last) pieces += Piece.Text(template.substring(last, match.range.first))
            pieces += Piece.Token(name = name, raw = match.value)
            last = match.range.last + 1
        }
        if (last < template.length) pieces += Piece.Text(template.substring(last))
        return pieces
    }

    /** The template text the [pieces] spell: the exact inverse of [parse]. */
    fun format(pieces: List<Piece>): String = pieces.joinToString(separator = "") { it.raw }

    /**
     * Repairs an edit made in the field. The editor hands back the text as typed ([after]) against the text it showed ([before]). When
     * the change touches a token, the whole token goes (a backspace into a chip removes the chip); a character typed inside a chip
     * lands just after it. An edit that touches no token is returned as typed.
     */
    fun repairEdit(before: String, after: String, names: Collection<String>): String {
        if (before == after) return after
        val prefix = before.commonPrefixWith(after).length
        val maxSuffix = minOf(before.length, after.length) - prefix
        var suffix = 0
        while (suffix < maxSuffix && before[before.length - 1 - suffix] == after[after.length - 1 - suffix]) suffix++
        var start = prefix
        var end = before.length - suffix
        val inserted = after.substring(prefix, after.length - suffix)
        var offset = 0
        for (piece in parse(before, names)) {
            val pieceStart = offset
            val pieceEnd = offset + piece.raw.length
            offset = pieceEnd
            if (piece !is Piece.Token) continue
            if (start == end) {
                // A pure insertion inside a token goes after the token, so the chip stays whole.
                if (start > pieceStart && start < pieceEnd) {
                    start = pieceEnd
                    end = pieceEnd
                }
            } else if (start < pieceEnd && end > pieceStart) {
                // A deletion or replacement that touches a token takes the whole token.
                start = minOf(start, pieceStart)
                end = maxOf(end, pieceEnd)
            }
        }
        return before.substring(0, start) + inserted + before.substring(end)
    }
}

/**
 * How the field draws a template: each known token as its label chip ([labels], the name when there is none) in [chip] colour, and
 * the braces gone. The stored text is unchanged; the cursor crosses a chip as one step.
 */
private class TemplateTokenVisual(
    private val names: List<String>,
    private val labels: Map<String, String>,
    private val chip: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val spans = ArrayList<Span>()
        val drawn = StringBuilder()
        val display = buildAnnotatedString {
            var rawStart = 0
            for (piece in TemplateTokens.parse(raw, names)) {
                val drawnStart = drawn.length
                val isToken = piece is TemplateTokens.Piece.Token
                val shown = if (piece is TemplateTokens.Piece.Token) labels[piece.name] ?: piece.name else piece.raw
                if (isToken) {
                    withStyle(SpanStyle(background = chip)) { append(shown) }
                } else {
                    append(shown)
                }
                drawn.append(shown)
                spans += Span(
                    rawStart = rawStart,
                    rawEnd = rawStart + piece.raw.length,
                    drawnStart = drawnStart,
                    drawnEnd = drawn.length,
                    token = isToken,
                )
                rawStart += piece.raw.length
            }
        }
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val o = offset.coerceIn(0, raw.length)
                for (span in spans) {
                    if (o < span.rawStart || o > span.rawEnd) continue
                    return when {
                        !span.token -> span.drawnStart + (o - span.rawStart)
                        o == span.rawStart -> span.drawnStart
                        else -> span.drawnEnd
                    }
                }
                return drawn.length
            }

            override fun transformedToOriginal(offset: Int): Int {
                val o = offset.coerceIn(0, drawn.length)
                for (span in spans) {
                    if (o < span.drawnStart || o > span.drawnEnd) continue
                    return when {
                        !span.token -> span.rawStart + (o - span.drawnStart)
                        o == span.drawnStart -> span.rawStart
                        else -> span.rawEnd
                    }
                }
                return raw.length
            }
        }
        return TransformedText(display, mapping)
    }

    /** One piece's place in the stored text ([rawStart] to [rawEnd]) and in the drawn text ([drawnStart] to [drawnEnd]). */
    private class Span(val rawStart: Int, val rawEnd: Int, val drawnStart: Int, val drawnEnd: Int, val token: Boolean)
}

/**
 * A template field (R.13b): an outlined field whose stored text keeps the braces, drawn with each token in [choices] as its label chip.
 * A backspace into a chip removes the chip; a typed letter lands after it. [supportingText] sits under the field, as in the other
 * settings fields.
 */
@Composable
fun TemplateTokenField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    choices: List<TemplateTokenChoice>,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: (@Composable () -> Unit)? = null,
) {
    val names = remember(choices) { choices.map { it.name } }
    val labels = remember(choices) { choices.associate { it.name to it.label } }
    val chip = OsTheme.colors.accentSoft
    val visual = remember(names, labels, chip) { TemplateTokenVisual(names, labels, chip) }
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onValueChange(TemplateTokens.repairEdit(value, typed, names)) },
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        visualTransformation = visual,
        supportingText = supportingText,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * The chips that add a token to a template (R.13b): a tap appends the token to the template (its braces are added for the person, who
 * never types one) through [onInsert], which gets the token's stored text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplateTokenChips(
    choices: List<TemplateTokenChoice>,
    onInsert: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { choice ->
            OsChip(text = choice.label, onClick = { onInsert("{${choice.name}}") })
        }
    }
}
