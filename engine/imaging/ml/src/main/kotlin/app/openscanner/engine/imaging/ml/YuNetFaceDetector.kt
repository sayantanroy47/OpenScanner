// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One face the detector found, in the picture's own pixels. The right eye is the person's right eye, the one on the image's left
 * as the picture is seen; it is the first landmark pair the network gives.
 */
data class FaceDetection(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val rightEyeX: Float,
    val rightEyeY: Float,
    val leftEyeX: Float,
    val leftEyeY: Float,
    val score: Float,
)

/**
 * The face detector this app ships (docs/models.md, A12c-315): OpenCV Zoo's YuNet, `face_detection_yunet_2023mar.onnx`, under the MIT
 * licence. It is the open detector that the licence rules allow; the ML Kit face detector is not used, as it is not open-source.
 */
object YuNetModel {
    const val ASSET_PATH: String = "models/face/face_detection_yunet_2023mar.onnx"

    /** The hash of the shipped file; `YuNetModelTest` fails if the asset and this value disagree. */
    val SPEC: ModelSpec = ModelSpec(
        id = "face_detection_yunet_2023mar",
        sha256 = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
    )
}

/**
 * Turns the network's output maps into faces, with the arithmetic of OpenCV's face detector. The network answers on three grids
 * (strides 8, 16 and 32). Each cell gives a score (the geometric mean of its face and objectness scores), a box as offsets from the
 * cell with a log size, and five landmarks. Cells below [SCORE_THRESHOLD] are dropped, and boxes that overlap a better one by more
 * than [NMS_IOU] are dropped.
 *
 * It does not use ONNX Runtime, so the host tests can drive it with synthetic maps.
 */
object YuNetDecoder {
    val STRIDES: IntArray = intArrayOf(8, 16, 32)
    const val SCORE_THRESHOLD: Float = 0.6f
    const val NMS_IOU: Float = 0.3f

    /** Values a cell gives for its landmarks: five points of two coordinates each. */
    private const val LANDMARK_VALUES: Int = 10

    /**
     * The faces in [maps], keyed `cls_8`, `obj_8`, `bbox_8` and `kps_8` (and the same for 16 and 32), from a network that ran on
     * [inputWidth] by [inputHeight] pixels. Boxes and landmarks are scaled by [scaleX] and [scaleY] back to the picture.
     */
    fun decode(
        maps: Map<String, FloatArray>,
        inputWidth: Int,
        inputHeight: Int,
        scaleX: Float,
        scaleY: Float,
    ): List<FaceDetection> {
        val candidates = ArrayList<FaceDetection>()
        for (stride in STRIDES) {
            val cls = maps.getValue("cls_$stride")
            val obj = maps.getValue("obj_$stride")
            val bbox = maps.getValue("bbox_$stride")
            val kps = maps.getValue("kps_$stride")
            val cols = inputWidth / stride
            val rows = inputHeight / stride
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val i = r * cols + c
                    val score = sqrt(clamp01(cls[i]) * clamp01(obj[i]))
                    if (score < SCORE_THRESHOLD) continue
                    val centreX = (c + bbox[i * 4]) * stride
                    val centreY = (r + bbox[i * 4 + 1]) * stride
                    val width = exp(bbox[i * 4 + 2]) * stride
                    val height = exp(bbox[i * 4 + 3]) * stride
                    val k = i * LANDMARK_VALUES
                    candidates += FaceDetection(
                        left = (centreX - width / 2) * scaleX,
                        top = (centreY - height / 2) * scaleY,
                        right = (centreX + width / 2) * scaleX,
                        bottom = (centreY + height / 2) * scaleY,
                        rightEyeX = (kps[k] + c) * stride * scaleX,
                        rightEyeY = (kps[k + 1] + r) * stride * scaleY,
                        leftEyeX = (kps[k + 2] + c) * stride * scaleX,
                        leftEyeY = (kps[k + 3] + r) * stride * scaleY,
                        score = score,
                    )
                }
            }
        }
        return suppress(candidates.sortedByDescending { it.score })
    }

    /** Greedy suppression: the best box is kept, and any box that overlaps a kept one by more than [NMS_IOU] is dropped. */
    private fun suppress(sorted: List<FaceDetection>): List<FaceDetection> {
        val kept = ArrayList<FaceDetection>()
        for (face in sorted) {
            if (kept.none { overlap(it, face) > NMS_IOU }) kept += face
        }
        return kept
    }

    private fun overlap(a: FaceDetection, b: FaceDetection): Float {
        val inter = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter
        return if (union <= 0f) 0f else inter / union
    }

    private fun clamp01(value: Float): Float = min(1f, max(0f, value))
}

/**
 * Finds the faces in a picture with YuNet, on the one ONNX runtime the app uses (M1 1.3-05). The picture is shrunk so its longest side
 * is at most [MAX_EDGE] and each side is a whole multiple of 32, as the network needs, and the boxes are scaled back to the picture.
 *
 * [detect] returns null when the model cannot run (a file that fails its hash, or a runtime error). A caller must treat that as "faces
 * could not be looked for", which is not the same as there being no face.
 */
class YuNetFaceDetector(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = YuNetModel.SPEC,
) {
    fun detect(picture: PixelImage): List<FaceDetection>? {
        val scale = min(1f, MAX_EDGE.toFloat() / max(picture.width, picture.height))
        val inputWidth = wholeMultiple(picture.width * scale)
        val inputHeight = wholeMultiple(picture.height * scale)
        return try {
            runtime.withSession(spec, modelBytes, variableShapes = true) { session ->
                val data = FloatArray(CHANNELS * inputWidth * inputHeight)
                fill(picture, inputWidth, inputHeight, data)
                val shape = longArrayOf(1, CHANNELS.toLong(), inputHeight.toLong(), inputWidth.toLong())
                OnnxTensor.createTensor(runtime.env, FloatBuffer.wrap(data), shape).use { tensor ->
                    session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                        val maps = HashMap<String, FloatArray>()
                        for (stride in YuNetDecoder.STRIDES) {
                            for (kind in OUTPUT_KINDS) {
                                val name = "${kind}_$stride"
                                val buffer = (result.get(name).get() as OnnxTensor).floatBuffer
                                maps[name] = FloatArray(buffer.remaining()).also { buffer.get(it) }
                            }
                        }
                        YuNetDecoder.decode(
                            maps = maps,
                            inputWidth = inputWidth,
                            inputHeight = inputHeight,
                            scaleX = picture.width.toFloat() / inputWidth,
                            scaleY = picture.height.toFloat() / inputHeight,
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Fills [out] with the picture as blue, green and red planes at 0 to 255, which is what the network was trained on. */
    private fun fill(picture: PixelImage, width: Int, height: Int, out: FloatArray) {
        val plane = width * height
        for (y in 0 until height) {
            val sy = min(picture.height - 1, ((y + HALF) * picture.height / height).toInt())
            for (x in 0 until width) {
                val sx = min(picture.width - 1, ((x + HALF) * picture.width / width).toInt())
                out[y * width + x] = picture.blue(sx, sy).toFloat()
                out[plane + y * width + x] = picture.green(sx, sy).toFloat()
                out[2 * plane + y * width + x] = picture.red(sx, sy).toFloat()
            }
        }
    }

    private fun wholeMultiple(length: Float): Int = max(STRIDE_MULTIPLE, (length / STRIDE_MULTIPLE).toInt() * STRIDE_MULTIPLE)

    companion object {
        /** The longest side the network sees, in pixels. */
        const val MAX_EDGE: Int = 640
        private const val CHANNELS = 3
        private const val STRIDE_MULTIPLE = 32
        private const val HALF = 0.5f
        private const val INPUT_NAME = "input"
        private val OUTPUT_KINDS = listOf("cls", "obj", "bbox", "kps")
    }
}
