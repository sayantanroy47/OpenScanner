// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import app.openscanner.core.designsystem.motion.LocalOsVisibilityScope

/**
 * Hands the entry's enter/exit scope to the design system, so a screen inside can mark an element that travels to the
 * next screen (`osSharedElement`). Wrap an entry's content in it; a screen composed outside navigation simply has no
 * scope, and its shared elements stay put.
 */
@Composable
fun NavScoped(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOsVisibilityScope provides LocalNavAnimatedContentScope.current, content = content)
}

/**
 * The camera's way in and out (idea board 18): the library dissolves into the viewfinder around the orb, with a slight
 * zoom, rather than sliding sideways like an ordinary page. The orb itself travels as a shared element.
 */
val CameraTransitions: Map<String, Any> =
    NavDisplay.transitionSpec { dissolveIn() } +
        NavDisplay.popTransitionSpec { dissolveOut() } +
        NavDisplay.predictivePopTransitionSpec { _ -> dissolveOut() }

private fun dissolveIn(): ContentTransform =
    (fadeIn(tween(DISSOLVE_MILLIS)) + scaleIn(tween(DISSOLVE_MILLIS), initialScale = 1.06f)) togetherWith
        (fadeOut(tween(DISSOLVE_MILLIS)) + scaleOut(tween(DISSOLVE_MILLIS), targetScale = 0.97f))

private fun dissolveOut(): ContentTransform =
    (fadeIn(tween(DISSOLVE_MILLIS)) + scaleIn(tween(DISSOLVE_MILLIS), initialScale = 0.97f)) togetherWith
        (fadeOut(tween(DISSOLVE_MILLIS)) + scaleOut(tween(DISSOLVE_MILLIS), targetScale = 1.06f))

private const val DISSOLVE_MILLIS = 380
