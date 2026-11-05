// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.openscanner.core.designsystem.theme.OsTheme
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

/**
 * Where the light catches the glass, as a fraction across the screen: 0 is the left edge, 1 the right (idea board 07).
 *
 * The dock's rim highlight and the orb's specular spot sit at this position, so tilting the phone slides them the way
 * a real reflection slides over glass. Read it in the **draw** phase (`drawWithContent`, `drawBehind`): it changes
 * many times a second, and a composition read would recompose the dock with every frame.
 */
val LocalTiltLight = staticCompositionLocalOf<State<Float>> { RestingLight }

/** The resting light: up and to the left, where the board's sheen starts. */
const val TILT_LIGHT_REST = 0.32f

private val RestingLight: State<Float> = mutableFloatStateOf(TILT_LIGHT_REST)

/**
 * Listens to gravity while the app is in front and provides [LocalTiltLight] to [content].
 *
 * One listener for the whole app, so the shell installs it once. Under reduce motion (or battery saver, which turns
 * motion off) no sensor is registered at all and the light stays at rest.
 */
@Composable
fun ProvideTiltLight(content: @Composable () -> Unit) {
    val enabled = OsTheme.motion.animationsEnabled
    val context = LocalContext.current
    val light = remember { Animatable(TILT_LIGHT_REST) }
    val target = remember { mutableFloatStateOf(TILT_LIGHT_REST) }

    LifecycleResumeEffect(enabled, context) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor =
            manager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            private var smoothed = 0f

            override fun onSensorChanged(event: SensorEvent) {
                // x is the gravity along the screen's width: a phone rolled to the right reads negative. The light
                // moves against the roll, as a reflection of a fixed lamp does.
                val roll = (event.values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
                smoothed += (roll - smoothed) * SMOOTHING
                // Quantised, so a phone lying still settles on one value: the filter only approaches the reading, and
                // without steps every event moved the light by a hair and redrew every glass surface, forever.
                val position = (TILT_LIGHT_REST + smoothed * TILT_RANGE).coerceIn(0.06f, 0.94f)
                // The margin past half a step is hysteresis: a reading that sits on a boundary does not flicker.
                if (abs(position - target.floatValue) > LIGHT_STEP * 0.75f) {
                    target.floatValue = Math.round(position / LIGHT_STEP) * LIGHT_STEP
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (enabled && sensor != null) {
            manager?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            target.floatValue = TILT_LIGHT_REST
        }
        onPauseOrDispose { manager?.unregisterListener(listener) }
    }

    LaunchedEffect(Unit) {
        // collectLatest: while a spring is running, each new target cancels it and starts from where the light is now.
        // With collect, every step the phone tilted through queued behind the last, and the light trailed the phone
        // by the whole queue.
        snapshotFlow { target.floatValue }.collectLatest { value ->
            light.animateTo(value, spring(dampingRatio = 0.9f, stiffness = 60f))
        }
    }

    CompositionLocalProvider(LocalTiltLight provides light.asState(), content = content)
}

/** How far the light travels for a full roll: most of the bar, never off its end. */
private const val TILT_RANGE = 0.85f

/** The smallest move of the light worth a redraw: a hundredth of the bar. */
private const val LIGHT_STEP = 0.01f

/** A low-pass filter over the sensor, so a hand's tremor does not shimmer the glass. */
private const val SMOOTHING = 0.18f
