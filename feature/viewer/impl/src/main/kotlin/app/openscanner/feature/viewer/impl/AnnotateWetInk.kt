// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import app.openscanner.engine.pdf.annot.PdfColor

/** One piece of a stroke on the front buffer: the line from ([fromX], [fromY]) to ([toX], [toY]), in screen pixels. */
internal data class WetSegment(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    /** The colour and opacity, as an ARGB value. */
    val argb: Int,
    /** The width, in screen pixels. */
    val width: Float,
)

/**
 * The wet ink of a stroke being drawn (M3 3.3, FR-ANN-002): each piece of the stroke goes straight to the display's front buffer as
 * the pen moves, so the ink does not wait for the page to be composed again. The committed stroke is drawn by the annotation
 * overlay until the page shows it from the file.
 *
 * Where the device cannot give a front buffer, [attach] reports it and [active] stays false: the overlay then draws the stroke itself,
 * as it did before (the Compose path), so the stroke is drawn either way.
 */
internal class WetInkLayer {
    private var renderer: CanvasFrontBufferedRenderer<WetSegment>? = null

    /**
     * True when the front buffer is ready to take a stroke. Otherwise the overlay draws the stroke instead.
     *
     * Every call on the renderer checks the version again, though [attach] makes one only on Android 10: lint cannot see that a
     * renderer that is not null was made there.
     */
    val active: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && renderer?.isValid() == true

    /** Takes the surface for the front buffer. False when the device gives none; the layer then stays inactive. */
    fun attach(surface: SurfaceView): Boolean {
        release()
        // The front-buffered renderer needs Android 10. The app runs from API 26, and a device before that draws the stroke itself: the
        // renderer's own calls there fail with an error that is not a RuntimeException, so it is not tried at all.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            renderer = CanvasFrontBufferedRenderer(surface, callback).also {
                // One cleared frame at once, so the surface shows the page through it before the first stroke.
                // A surface not created yet refuses it; the clear in onDrawMultiBufferedLayer then comes with the first commit.
                runCatching { it.renderMultiBufferedLayer(emptyList()) }
            }
            true
        } catch (unsupported: RuntimeException) {
            renderer = null
            false
        }
    }

    /** Adds one piece of the stroke to the front buffer. Nothing happens while the layer is inactive. */
    fun draw(segment: WetSegment) {
        val current = renderer ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && current.isValid()) current.renderFrontBufferedLayer(segment)
    }

    /** Removes the wet stroke from the front buffer, once the stroke has been committed or cancelled. */
    fun clear() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) renderer?.clear()
    }

    /** Gives the surface back. The layer is inactive afterwards, and can be attached again. */
    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) renderer?.release(true)
        renderer = null
    }

    private val callback = object : CanvasFrontBufferedRenderer.Callback<WetSegment> {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: WetSegment) {
            paint.color = param.argb
            paint.strokeWidth = param.width
            canvas.drawLine(param.fromX, param.fromY, param.toX, param.toY, paint)
        }

        /**
         * The committed layer is drawn by the page and the overlay, not by this surface, so this layer is only cleared. A buffer left
         * as it came is not transparent on every device: on the emulator it showed solid black over the whole page in annotate mode.
         */
        override fun onDrawMultiBufferedLayer(
            canvas: Canvas,
            bufferWidth: Int,
            bufferHeight: Int,
            params: Collection<out WetSegment>,
        ) {
            canvas.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        }
    }
}

/**
 * The surface the wet ink is drawn on. It sits over the pages and under the annotation overlay, and is transparent except where a
 * stroke is, so the page and the chrome show through it.
 */
@Composable
internal fun WetInkSurface(layer: WetInkLayer, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context: Context ->
            SurfaceView(context).apply {
                // Above the window, not behind it: a surface behind the window shows through a hole the window cuts for it, and an
                // empty one there showed the page as solid black. On top and translucent, only the wet stroke covers anything.
                setZOrderOnTop(true)
                holder.setFormat(PixelFormat.TRANSLUCENT)
                layer.attach(this)
            }
        },
        onRelease = { layer.release() },
    )
}

/** A colour and an opacity as the ARGB value the front buffer draws with. */
internal fun argbOf(color: PdfColor, opacity: Float): Int {
    fun channel(value: Float): Int = (value * 255f + 0.5f).toInt().coerceIn(0, 255)
    val alpha = channel(opacity.coerceIn(0f, 1f))
    return (alpha shl 24) or (channel(color.red) shl 16) or (channel(color.green) shl 8) or channel(color.blue)
}
