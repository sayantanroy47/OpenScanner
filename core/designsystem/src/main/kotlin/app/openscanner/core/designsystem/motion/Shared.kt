// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * Continuity between screens: one element handed from the screen that is leaving to the one that is arriving, so the
 * eye follows it instead of re-finding it (PRD §12 "shared-element continuity").
 *
 * - The Scan orb becomes the camera's shutter and back again (idea board 18).
 * - A document's cover grows out of its library thumbnail (idea board 25).
 *
 * The shell provides [LocalOsSharedTransitionScope] once, around everything; each navigation entry provides its own
 * [LocalOsVisibilityScope] (`NavScoped` in `core:navigation`). A screen composed anywhere else (a screenshot test, a
 * preview) has neither, and [osSharedElement] is then a no-op rather than a crash.
 */
val LocalOsSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The enter/exit scope the current screen is animating in; null outside navigation. */
val LocalOsVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Keys for the elements that travel between screens. */
object SharedKeys {
    /** The dock's Scan orb and the camera's shutter. */
    const val SCAN_ORB = "scan-orb"

    /** A document's first page: the library card's thumbnail and the document screen's cover. */
    fun cover(documentId: String) = "cover-$documentId"
}

/**
 * Marks this element as the one that travels under [key]. Under reduce motion, or outside a shared transition, the
 * modifier does nothing and each screen draws its own copy in place.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.osSharedElement(
    key: Any,
    visibilityScope: AnimatedVisibilityScope? = LocalOsVisibilityScope.current,
): Modifier {
    val shared = LocalOsSharedTransitionScope.current ?: return this
    val visibility = visibilityScope ?: return this
    if (!OsTheme.motion.animationsEnabled) return this
    return with(shared) {
        this@osSharedElement.sharedElement(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = visibility,
            boundsTransform = TravelBounds,
        )
    }
}

/** The travelling element moves on the app's expressive spring: a little overshoot, like the orb's own press. */
@OptIn(ExperimentalSharedTransitionApi::class)
private val TravelBounds = BoundsTransform { _: Rect, _: Rect ->
    spring(dampingRatio = 0.82f, stiffness = 260f, visibilityThreshold = Rect.VisibilityThreshold)
}
