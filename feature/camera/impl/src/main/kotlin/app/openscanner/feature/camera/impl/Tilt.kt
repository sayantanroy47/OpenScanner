// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * How far the phone is from flat, and which way it leans (FR-CAP-007, M1 1.4-11).
 *
 * A page photographed with the phone tilted comes out as a trapezoid, and the perspective correction that
 * straightens it costs sharpness at the far edge. Holding the phone parallel to the page is the cheapest fix there
 * is, and what the level indicator is for.
 *
 * @param degrees the angle between the screen's normal and straight up, 0 when the phone lies flat
 * @param directionDegrees the direction of the lean in the screen's plane: 0 points to the screen's right, 90 down
 */
data class Tilt(val degrees: Float, val directionDegrees: Float) {
    /** True within two degrees of flat, where the indicator calls it level. */
    val isLevel: Boolean get() = degrees < LEVEL_DEGREES

    companion object {
        const val LEVEL_DEGREES = 2f
        val Flat = Tilt(0f, 0f)

        /** From a gravity vector in the device's own axes (x right, y up the screen, z out of it). */
        fun fromGravity(x: Float, y: Float, z: Float): Tilt {
            val magnitude = sqrt(x * x + y * y + z * z)
            if (magnitude < MIN_GRAVITY) return Flat
            val degrees = Math.toDegrees(acos((z / magnitude).coerceIn(-1f, 1f).toDouble())).toFloat()
            // Gravity pulls toward the low side; the screen's y axis points up, so down-screen is -y.
            val direction = Math.toDegrees(atan2(-y.toDouble(), x.toDouble())).toFloat()
            return Tilt(degrees.coerceAtMost(MAX_DEGREES), direction)
        }

        private const val MIN_GRAVITY = 1f
        private const val MAX_DEGREES = 90f
    }
}

/** The device's tilt while [enabled], updated at the sensor's UI rate; flat when there is no sensor. */
@Composable
internal fun rememberDeviceTilt(enabled: Boolean): Tilt {
    val context = LocalContext.current
    var tilt by remember { mutableStateOf(Tilt.Flat) }
    DisposableEffect(enabled) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val gravity = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val next = Tilt.fromGravity(event.values[0], event.values[1], event.values[2])
                // Quantised to half a degree: a level indicator that redraws on sensor noise is a trembling one.
                if (kotlin.math.abs(next.degrees - tilt.degrees) >= STEP_DEGREES || next.isLevel != tilt.isLevel) {
                    tilt = next
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (enabled && manager != null && gravity != null) {
            manager.registerListener(listener, gravity, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { manager?.unregisterListener(listener) }
    }
    return tilt
}

private const val STEP_DEGREES = 0.5f
