// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.ColorTokens
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * A theme family drawn as a tiny phone (idea board 29): its paper, a title, four pages, and the dock with its orb, in
 * that family's own colours. Settings lists one per registered family, so the choice is made by looking rather than by
 * reading names.
 */
@Composable
fun ThemeSwatch(
    colors: ColorTokens,
    name: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * The orb's saffron. The real orb is bright in both themes, so this is the family's dark accent rather than the
     * ink-dark accent a light palette uses for text.
     */
    orb: Color = colors.accent,
) {
    val phone = RoundedCornerShape(16.dp)
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .osFocusRing(interaction, phone)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(width = 66.dp, height = 122.dp)
                .then(
                    if (selected) {
                        Modifier.border(2.dp, OsTheme.colors.ink, RoundedCornerShape(19.dp)).padding(4.dp)
                    } else {
                        Modifier.padding(4.dp)
                    },
                )
                .shadow(6.dp, phone)
                .clip(phone)
                .background(colors.background)
                .border(1.dp, colors.outline, phone),
        ) {
            Box(
                Modifier
                    .padding(start = 7.dp, top = 10.dp)
                    .size(width = 24.dp, height = 5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.ink),
            )
            Column(
                Modifier.padding(start = 7.dp, end = 7.dp, top = 22.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                repeat(2) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        repeat(2) {
                            Box(
                                Modifier
                                    .size(width = 20.dp, height = 26.dp)
                                    .shadow(2.dp, RoundedCornerShape(1.5.dp))
                                    .background(SwatchPage, RoundedCornerShape(1.5.dp)),
                            )
                        }
                    }
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 6.dp, end = 6.dp, bottom = 8.dp)
                    .fillMaxWidth()
                    .height(17.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.field)
                    .border(1.dp, colors.rim, RoundedCornerShape(9.dp)),
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = (-6).dp)
                    .size(21.dp)
                    .clip(CircleShape)
                    // The family's own saffron, lit from the top left like the real orb. The light is placed in
                    // proportion to the orb, so it sits the same on every screen density.
                    .drawWithCache {
                        val light = Brush.radialGradient(
                            0f to Color.White.copy(alpha = 0.8f),
                            0.38f to orb,
                            1f to orb.deeper(),
                            center = Offset(size.width * 0.3f, size.height * 0.27f),
                            radius = size.minDimension * 1.1f,
                        )
                        onDrawBehind { drawRect(light) }
                    },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = name,
            color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text = detail,
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(78.dp),
        )
    }
}

/** The accent a shade deeper, for the shadowed side of the swatch's orb. */
private fun Color.deeper(): Color = copy(red = red * 0.8f, green = green * 0.75f, blue = blue * 0.7f)

/** A scanned page in the swatch: paper is paper whichever theme frames it. */
private val SwatchPage = Color(0xFFEFEBE4)
