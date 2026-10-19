// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.icon

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.RenderVectorGroup
import androidx.compose.ui.graphics.vector.VectorConfig
import androidx.compose.ui.graphics.vector.VectorProperty
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import app.openscanner.core.designsystem.theme.OsTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Draws a Fold icon with its saffron detail and its tap moment (idea board 01 and 02).
 *
 * - [active] lights the icon's one accent detail ([FoldPart.SPARK], [FoldPart.SPARK_FILL], [FoldPart.KNOB]): the
 *   dock's current stop, a chosen mode, the torch when it is on.
 * - [play] runs the icon's own motion each time it changes (the bin's lid lifts, the bolt strikes, the check draws
 *   itself). The first value it is composed with does not play, so an icon never animates just for appearing.
 *
 * **Under reduce motion nothing moves**: the icon draws its resting state and [play] is ignored. The accent still
 * follows [active], because that is information, not motion.
 *
 * Plain Material `Icon(OsIcons.X, tint = …)` still works and draws the resting, inactive icon; this composable is
 * for the places that select or animate.
 */
@Composable
fun OsIcon(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = OsTheme.colors.ink,
    active: Boolean = false,
    accent: Color = OsTheme.colors.accent,
    play: Int = 0,
) {
    val motion = FoldMotions.forIcon(icon.name)
    val animationsEnabled = OsTheme.motion.animationsEnabled
    val progress = remember(icon) { Animatable(1f) }
    val first = remember(icon) { intArrayOf(play) }
    LaunchedEffect(play, icon) {
        if (play == first[0] || !animationsEnabled) return@LaunchedEffect
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = motion.durationMillis, easing = LinearEasing))
    }
    val t = progress.value
    val configs = remember(t, tint, accent, active, icon) { configsFor(motion, t, tint, accent, active) }
    val painter = rememberVectorPainter(
        defaultWidth = icon.defaultWidth,
        defaultHeight = icon.defaultHeight,
        viewportWidth = icon.viewportWidth,
        viewportHeight = icon.viewportHeight,
        name = icon.name,
        autoMirror = icon.autoMirror,
    ) { _, _ -> RenderVectorGroup(group = icon.root, configs = configs) }
    Image(
        painter = painter,
        contentDescription = null,
        modifier = modifier.then(
            if (contentDescription != null) {
                Modifier.semantics {
                    this.contentDescription = contentDescription
                    role = Role.Image
                }
            } else {
                Modifier
            },
        ),
    )
}

/** Colours first, then the motion's values for this instant layered over them. */
private fun configsFor(
    motion: FoldMotion,
    t: Float,
    tint: Color,
    accent: Color,
    active: Boolean,
): Map<String, VectorConfig> {
    val ink = SolidColor(tint)
    val lit = SolidColor(if (active) accent else tint)
    val parts = HashMap<String, MutableMap<VectorProperty<*>, Any>>()
    fun part(name: String) = parts.getOrPut(name) { HashMap() }
    part(FoldPart.INK)[VectorProperty.Stroke] = ink
    part(FoldPart.TRIM)[VectorProperty.Stroke] = ink
    part(FoldPart.SPARK)[VectorProperty.Stroke] = lit
    part(FoldPart.TRIM_SPARK)[VectorProperty.Stroke] = lit
    part(FoldPart.KNOB)[VectorProperty.Stroke] = lit
    part(FoldPart.KNOB)[VectorProperty.Fill] = lit
    part(FoldPart.SPARK_FILL)[VectorProperty.Fill] = SolidColor(accent)
    part(FoldPart.SPARK_FILL)[VectorProperty.FillAlpha] = if (active) 1f else 0f
    if (t < 1f) motion.apply(t, active) { name, property, value -> part(name)[property] = value }
    return parts.mapValues { (_, values) -> PartConfig(values) }
}

private class PartConfig(private val values: Map<VectorProperty<*>, Any>) : VectorConfig {
    @Suppress("UNCHECKED_CAST")
    override fun <T> getOrDefault(property: VectorProperty<T>, defaultValue: T): T =
        (values[property] as T?) ?: defaultValue
}

/** One icon's tap moment: [apply] writes the values of the moving parts at time `t` in `0..1`. */
internal class FoldMotion(
    val durationMillis: Int,
    val apply: (t: Float, active: Boolean, set: (String, VectorProperty<*>, Any) -> Unit) -> Unit,
)

/**
 * The family's motions, by icon name. Each lasts about half a second and ends exactly where it started, so the icon at
 * rest is the same picture whether or not it ever moved.
 */
internal object FoldMotions {
    private val press = FoldMotion(360) { t, _, set ->
        val s = 1f - 0.14f * bump(t)
        set(FoldPart.ROOT, VectorProperty.ScaleX, s)
        set(FoldPart.ROOT, VectorProperty.ScaleY, s)
    }

    private val byName: Map<String, FoldMotion> = mapOf(
        "Delete" to FoldMotion(620) { t, _, set ->
            set("lid", VectorProperty.Rotation, -24f * bump(t))
            set("lid", VectorProperty.TranslateY, -1.2f * bump(t))
        },
        "Flash" to FoldMotion(640) { t, active, set ->
            // Two strikes, then it settles on or off.
            val alpha = when {
                t < 0.12f -> 1f
                t < 0.22f -> 0f
                t < 0.34f -> 1f
                else -> if (active) 1f else (1f - (t - 0.34f) / 0.66f).coerceAtLeast(0f)
            }
            set(FoldPart.SPARK_FILL, VectorProperty.FillAlpha, alpha)
        },
        "Check" to FoldMotion(420) { t, _, set -> set(FoldPart.TRIM, VectorProperty.TrimPathEnd, easeOut(t)) },
        "Shield" to FoldMotion(520) { t, _, set ->
            set(FoldPart.TRIM_SPARK, VectorProperty.TrimPathEnd, easeOut((t - 0.2f) / 0.8f))
        },
        "Settings" to FoldMotion(620) { t, _, set ->
            set("k1", VectorProperty.TranslateX, -5.5f * bump(t))
            set("k2", VectorProperty.TranslateX, 5.5f * bump(t))
        },
        "Share" to FoldMotion(680) { t, _, set ->
            // The plane flies off to the top right and comes back in from the bottom left.
            if (t < 0.45f) {
                val u = easeIn(t / 0.45f)
                set("plane", VectorProperty.TranslateX, 9f * u)
                set("plane", VectorProperty.TranslateY, -9f * u)
                set(FoldPart.INK, VectorProperty.StrokeAlpha, 1f - u)
                set(FoldPart.SPARK_FILL, VectorProperty.FillAlpha, 0f)
            } else {
                val v = easeOut((t - 0.45f) / 0.55f)
                set("plane", VectorProperty.TranslateX, -9f * (1f - v))
                set("plane", VectorProperty.TranslateY, 9f * (1f - v))
                set(FoldPart.INK, VectorProperty.StrokeAlpha, v)
            }
        },
        "Rotate" to FoldMotion(620) { t, _, set -> set("page", VectorProperty.Rotation, 360f * easeInOut(t)) },
        "Library" to FoldMotion(560) { t, _, set ->
            set("back", VectorProperty.TranslateX, 1.6f * bump(t))
            set("back", VectorProperty.TranslateY, -1.2f * bump(t))
            set("front", VectorProperty.TranslateX, -1f * bump(t))
            set("front", VectorProperty.TranslateY, 0.6f * bump(t))
        },
        "Pages" to FoldMotion(560) { t, _, set ->
            set("back", VectorProperty.Rotation, 8f * bump(t))
            set("front", VectorProperty.Rotation, -6f * bump(t))
        },
        "Scan" to FoldMotion(700) { t, _, set ->
            set("beam", VectorProperty.TranslateY, -4.5f * sin(2f * PI.toFloat() * t) * (1f - t))
        },
        "Search" to FoldMotion(560) { t, _, set ->
            set("lens", VectorProperty.Rotation, -16f * sin(2f * PI.toFloat() * t) * (1f - t))
        },
        "Camera" to FoldMotion(420) { t, _, set ->
            val s = 1f - 0.4f * bump(t)
            set("iris", VectorProperty.ScaleX, s)
            set("iris", VectorProperty.ScaleY, s)
        },
        "Crop" to FoldMotion(520) { t, _, set ->
            set("a", VectorProperty.TranslateX, -1.4f * bump(t))
            set("a", VectorProperty.TranslateY, 1.4f * bump(t))
            set("b", VectorProperty.TranslateX, 1.4f * bump(t))
            set("b", VectorProperty.TranslateY, -1.4f * bump(t))
        },
        "Copy" to FoldMotion(460) { t, _, set ->
            set("front", VectorProperty.TranslateX, -3f * (1f - spring(t)))
            set("front", VectorProperty.TranslateY, -3f * (1f - spring(t)))
        },
        "Download" to FoldMotion(520) { t, _, set -> set("arrow", VectorProperty.TranslateY, 3f * bump(t)) },
        "Print" to FoldMotion(560) { t, _, set -> set("sheet", VectorProperty.TranslateY, 3.5f * (1f - spring(t))) },
        "Edit" to FoldMotion(620) { t, _, set ->
            set("pen", VectorProperty.Rotation, -14f * sin(2f * PI.toFloat() * t) * (1f - t))
        },
        "Language" to FoldMotion(700) { t, _, set ->
            set("meridian", VectorProperty.ScaleX, cos(PI.toFloat() * easeInOut(t)).let { if (it < 0f) -it else it })
        },
        "Add" to FoldMotion(420) { t, _, set -> set(FoldPart.ROOT, VectorProperty.Rotation, 90f * spring(t)) },
        "Close" to FoldMotion(420) { t, _, set -> set(FoldPart.ROOT, VectorProperty.Rotation, 90f * spring(t)) },
        "Undo" to FoldMotion(520) { t, _, set -> set(FoldPart.ROOT, VectorProperty.Rotation, -40f * bump(t)) },
        "ChevronRight" to FoldMotion(380) { t, _, set ->
            set(FoldPart.ROOT, VectorProperty.TranslateX, 2.5f * bump(t))
        },
        "Back" to FoldMotion(380) { t, _, set -> set(FoldPart.ROOT, VectorProperty.TranslateX, -2.5f * bump(t)) },
        "NudgeLeft" to FoldMotion(380) { t, _, set -> set(FoldPart.ROOT, VectorProperty.TranslateX, -2.5f * bump(t)) },
        "NudgeRight" to FoldMotion(380) { t, _, set -> set(FoldPart.ROOT, VectorProperty.TranslateX, 2.5f * bump(t)) },
        "ChevronUp" to FoldMotion(380) { t, _, set -> set(FoldPart.ROOT, VectorProperty.TranslateY, -2.5f * bump(t)) },
        "ChevronDown" to FoldMotion(380) { t, _, set -> set(FoldPart.ROOT, VectorProperty.TranslateY, 2.5f * bump(t)) },
    )

    fun forIcon(name: String): FoldMotion = byName[name] ?: press
}

/** 0 → 1 → 0, quick out and a softer return. */
internal fun bump(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.4f) easeOut(x / 0.4f) else 1f - easeInOut((x - 0.4f) / 0.6f)
}

internal fun easeOut(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return 1f - (1f - x) * (1f - x) * (1f - x)
}

internal fun easeIn(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x
}

internal fun easeInOut(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } / 2f
}

/** 0 → 1 with a small overshoot, like the app's springs. Exactly 1 at `t = 1`. */
internal fun spring(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    if (x >= 1f) return 1f
    return 1f - exp(-6f * x) * cos(9f * x)
}
