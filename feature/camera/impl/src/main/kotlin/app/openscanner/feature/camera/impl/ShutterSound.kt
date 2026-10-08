// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.media.MediaActionSound
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

/**
 * Whether a shutter sound is mandatory here (FR-CAP-007, M1 1.4-12).
 *
 * Some places require a camera to make a sound when it takes a picture, and a person in one of them must not be
 * able to switch it off by accident or on purpose. Android 16 says so itself, through
 * `MediaActionSound.mustPlayShutterSound()`; before that the only signal is the region, and two regions are
 * well known to require it. The user's own setting decides everywhere else, and the setting row says
 * "always on where the law requires it" for exactly this reason.
 */
object ShutterSoundPolicy {
    /** Region codes known to require a shutter sound on any device sold there. */
    private val REGIONS = setOf("JP", "KR")

    /** True when the sound must play whatever the user chose. */
    fun forced(country: String?, platformSaysMust: Boolean): Boolean =
        platformSaysMust || country?.uppercase(Locale.ROOT) in REGIONS

    /** True when a capture should make the sound: the user wants it, or the region requires it. */
    fun shouldPlay(userWants: Boolean, country: String?, platformSaysMust: Boolean): Boolean =
        userWants || forced(country, platformSaysMust)
}

/**
 * Plays the shutter click each time a capture begins.
 *
 * `MediaActionSound` rather than a bundled sample: it plays the sound the device's own camera makes, through the
 * system's camera-sound stream, which is the stream the region rules apply to and the one the user's ringer
 * settings already govern.
 */
@Composable
internal fun ShutterSound(capturing: Boolean, userWants: Boolean) {
    val sound = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    DisposableEffect(sound) { onDispose { sound.release() } }
    val country = LocalConfiguration.current.locales.get(0)?.country
    val mustPlay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && MediaActionSound.mustPlayShutterSound()
    LaunchedEffect(capturing) {
        if (capturing && ShutterSoundPolicy.shouldPlay(userWants, country, mustPlay)) {
            sound.play(MediaActionSound.SHUTTER_CLICK)
        }
    }
}
