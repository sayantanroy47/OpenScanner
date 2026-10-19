// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState

/**
 * Hardware keys, handed from the activity to whichever screen wants them (M1 1.13-04).
 *
 * The activity owns `onKeyDown`; a screen that cares - the camera, for the volume keys as a shutter - registers while it is on
 * screen and unregisters when it leaves. Only the most recent registration receives a key, so a screen shown over the camera
 * takes the keys from it without the camera having to know, and the keys are the system's again the moment nobody holds them.
 */
class KeyEventDispatcher {
    private val handlers = ArrayList<(Int) -> Boolean>()

    /** Registers [handler]; call the returned function to remove it. */
    fun register(handler: (keyCode: Int) -> Boolean): () -> Unit {
        handlers += handler
        return { handlers.remove(handler) }
    }

    /** Offers [keyCode] to the most recent handler; true when it took the key, so the activity must not. */
    fun dispatch(keyCode: Int): Boolean = handlers.lastOrNull()?.invoke(keyCode) ?: false
}

val LocalKeyEventDispatcher = compositionLocalOf<KeyEventDispatcher?> { null }

/** Receives hardware key presses while this is in the composition; return true to say the key was used. */
@Composable
fun OnHardwareKey(handler: (keyCode: Int) -> Boolean) {
    val dispatcher = LocalKeyEventDispatcher.current
    val current = rememberUpdatedState(handler)
    DisposableEffect(dispatcher) {
        val remove = dispatcher?.register { current.value(it) }
        onDispose { remove?.invoke() }
    }
}
