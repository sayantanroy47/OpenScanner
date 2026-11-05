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
import androidx.compose.ui.platform.LocalView
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How far the phone is from flat, and which way it leans (FR-CAP-007, M1 1.4-11).
 *
 * A page photographed with the phone tilted comes out as a trapezoid, and the perspective correction that
 * straightens it costs sharpness at the far edge. Holding the phone parallel to the page is the cheapest fix there
 * is, and what the level indicator is for.
 *
 * @param degrees the angle between the screen's normal and straight up, 0 when the phone lies flat
 * @param directionDegrees the direction of the low side in the screen's plane, as the person sees the screen: 0 points to
 *   the screen's right, 90 down, 180 left, -90 up (screen coordinates, y down, as the needle is drawn)
 */
data class Tilt(val degrees: Float, val directionDegrees: Float) {
    /** True within two degrees of flat, where the indicator calls it level. */
    val isLevel: Boolean get() = degrees < LEVEL_DEGREES

    /**
     * Where the level's dot sits, as shares of the ring's radius, each from -1 to 1 (x to the right, y down). The dot sits toward the
     * high side, as the bubble of a spirit level does, so lowering that side brings it back to the centre. It reaches the ring's
     * edge at [FULL_SCALE_DEGREES] and stays there beyond it.
     */
    fun bubbleOffset(): Pair<Float, Float> {
        val share = (degrees / FULL_SCALE_DEGREES).coerceIn(0f, 1f)
        val toward = Math.toRadians((directionDegrees + HALF).toDouble())
        return (cos(toward) * share).toFloat() to (sin(toward) * share).toFloat()
    }

    companion object {
        const val LEVEL_DEGREES = 2f

        /** The tilt at which the level's dot reaches the ring's edge (A1-008). */
        const val FULL_SCALE_DEGREES = 15f
        val Flat = Tilt(0f, 0f)

        /**
         * From a gravity reading in the device's own axes, which do not turn with the screen: x to the right and y up along
         * the natural (portrait) screen, z out of it. [displayRotation] is `Display.getRotation()`, 0 to 3 quarter turns.
         *
         * The sign, derived again for A1b-004 and A1b-020 from the platform's sensor documentation: an accelerometer or
         * gravity sensor reports the force that holds the phone up, so a phone at rest on a table reads +9.81 on z, and the
         * reading points away from the ground. Raise the top edge and the y axis tilts up, so y goes positive; the low side
         * is then the bottom, which is -y in the device's axes. The low side is the reading's opposite projected on the
         * screen, (-x, -y) with y up, which is (-x, +y) in the screen's y-down coordinates the needle uses: atan2(y, -x). A
         * raised top gives 90 (down the screen) and a raised right edge 180 (left). The earlier atan2(-y, x) pointed at the
         * raised side, so the flip the first audit made was right.
         *
         * A screen turned into landscape draws in axes turned with it while the sensor's stay put. With the display rotated
         * by r quarter turns (ROTATION_90: the phone turned a quarter counter-clockwise, its natural top on the left) the
         * screen's right is the device's -y and the screen's up its +x, so every direction turns back by r quarter turns:
         * the low side in the screen's frame is the device's angle minus 90 r degrees, folded into (-180, 180].
         */
        fun fromGravity(x: Float, y: Float, z: Float, displayRotation: Int = 0): Tilt {
            val magnitude = sqrt(x * x + y * y + z * z)
            if (magnitude < MIN_GRAVITY) return Flat
            val degrees = Math.toDegrees(acos((z / magnitude).coerceIn(-1f, 1f).toDouble())).toFloat()
            val device = Math.toDegrees(atan2(y.toDouble(), -x.toDouble())).toFloat()
            return Tilt(degrees.coerceAtMost(MAX_DEGREES), fold(device - QUARTER * Math.floorMod(displayRotation, 4)))
        }

        /** [angle] in (-180, 180]. */
        private fun fold(angle: Float): Float {
            var a = angle % FULL
            if (a <= -HALF) a += FULL
            if (a > HALF) a -= FULL
            return a
        }

        private const val QUARTER = 90f
        private const val HALF = 180f
        private const val FULL = 360f

        private const val MIN_GRAVITY = 1f
        private const val MAX_DEGREES = 90f

        /** The signed difference from [b] to [a], in (-180, 180]. */
        fun angleBetween(a: Float, b: Float): Float = fold(a - b)
    }
}

/**
 * The device's tilt while [enabled], in the frame of the screen as it is drawn now, updated at the sensor's UI rate; flat when
 * there is no sensor. The display's rotation is read with each reading, so a phone turned into landscape points the needle
 * the right way at once (A1b-020).
 */
@Composable
internal fun rememberDeviceTilt(enabled: Boolean): Tilt {
    val context = LocalContext.current
    val view = LocalView.current
    var tilt by remember { mutableStateOf(Tilt.Flat) }
    DisposableEffect(enabled) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val gravity = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val rotation = view.display?.rotation ?: 0
                val next = Tilt.fromGravity(event.values[0], event.values[1], event.values[2], rotation)
                // Quantised to half a degree of tilt and a few degrees of direction: a level indicator that redraws on sensor
                // noise is a trembling one. The direction counts too, or a lean that swung round at the same angle left the
                // needle pointing the old way.
                // Lying flat the direction is noise, and the indicator shows a dot then, so only a lean's direction counts.
                val swing = kotlin.math.abs(Tilt.angleBetween(next.directionDegrees, tilt.directionDegrees))
                val turned = !next.isLevel && swing >= STEP_DIRECTION
                if (kotlin.math.abs(next.degrees - tilt.degrees) >= STEP_DEGREES || next.isLevel != tilt.isLevel || turned) {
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
private const val STEP_DIRECTION = 5f
