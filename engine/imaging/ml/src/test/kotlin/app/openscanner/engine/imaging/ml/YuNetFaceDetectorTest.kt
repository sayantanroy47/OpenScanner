// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.engine.ml.onnx.ModelSpec
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.ln

/** The YuNet decoder's arithmetic on synthetic output maps, and the shipped model file's hash (A12c-315). */
class YuNetFaceDetectorTest {
    /** Output maps for a 64 by 64 input with every cell empty: scores zero, so nothing is found until a test fills one in. */
    private fun emptyMaps(): HashMap<String, FloatArray> {
        val maps = HashMap<String, FloatArray>()
        for (stride in YuNetDecoder.STRIDES) {
            val cells = (64 / stride) * (64 / stride)
            maps["cls_$stride"] = FloatArray(cells)
            maps["obj_$stride"] = FloatArray(cells)
            maps["bbox_$stride"] = FloatArray(cells * 4)
            maps["kps_$stride"] = FloatArray(cells * 10)
        }
        return maps
    }

    /**
     * Fills the cell at [row], [col] of the stride-8 grid: its score (cls and obj both [score]), its box offsets and log sizes, and its
     * landmarks as offsets from the cell in units of the stride.
     */
    private fun putFace(
        maps: HashMap<String, FloatArray>,
        row: Int,
        col: Int,
        score: Float,
        centre: Pair<Float, Float>,
        logSize: Pair<Float, Float>,
        rightEye: Pair<Float, Float>,
        leftEye: Pair<Float, Float>,
    ) {
        val cols = 64 / 8
        val i = row * cols + col
        maps.getValue("cls_8")[i] = score
        maps.getValue("obj_8")[i] = score
        maps.getValue("bbox_8")[i * 4] = centre.first
        maps.getValue("bbox_8")[i * 4 + 1] = centre.second
        maps.getValue("bbox_8")[i * 4 + 2] = logSize.first
        maps.getValue("bbox_8")[i * 4 + 3] = logSize.second
        maps.getValue("kps_8")[i * 10] = rightEye.first
        maps.getValue("kps_8")[i * 10 + 1] = rightEye.second
        maps.getValue("kps_8")[i * 10 + 2] = leftEye.first
        maps.getValue("kps_8")[i * 10 + 3] = leftEye.second
    }

    @Test
    fun a_cell_with_a_strong_score_gives_its_box_and_eyes_scaled_to_the_picture() {
        val maps = emptyMaps()
        // Cell (row 2, column 3) of the stride-8 grid: centre (28, 20) in the network's pixels, 32 by 32, eyes at (24.8, 17.6) and (31.2, 17.6).
        putFace(
            maps,
            2,
            3,
            score = 0.9f,
            centre = 0.5f to 0.5f,
            logSize = ln(4f) to ln(4f),
            rightEye = 0.1f to 0.2f,
            leftEye = 0.9f to 0.2f,
        )

        val faces = YuNetDecoder.decode(maps, inputWidth = 64, inputHeight = 64, scaleX = 1f, scaleY = 1f)

        assertThat(faces).hasSize(1)
        val face = faces.single()
        assertThat(face.left).isWithin(1e-3f).of(12f)
        assertThat(face.right).isWithin(1e-3f).of(44f)
        assertThat(face.top).isWithin(1e-3f).of(4f)
        assertThat(face.bottom).isWithin(1e-3f).of(36f)
        assertThat(face.rightEyeX).isWithin(1e-3f).of(24.8f)
        assertThat(face.rightEyeY).isWithin(1e-3f).of(17.6f)
        assertThat(face.leftEyeX).isWithin(1e-3f).of(31.2f)
        assertThat(face.score).isWithin(1e-3f).of(0.9f)
    }

    @Test
    fun the_boxes_are_scaled_back_to_the_picture_it_was_shrunk_from() {
        val maps = emptyMaps()
        putFace(
            maps,
            2,
            3,
            score = 0.9f,
            centre = 0.5f to 0.5f,
            logSize = ln(4f) to ln(4f),
            rightEye = 0.1f to 0.2f,
            leftEye = 0.9f to 0.2f,
        )

        val face = YuNetDecoder.decode(maps, 64, 64, scaleX = 2f, scaleY = 0.5f).single()

        assertThat(face.left).isWithin(1e-3f).of(24f)
        assertThat(face.right).isWithin(1e-3f).of(88f)
        assertThat(face.top).isWithin(1e-3f).of(2f)
        assertThat(face.bottom).isWithin(1e-3f).of(18f)
    }

    @Test
    fun a_cell_below_the_score_threshold_is_not_a_face() {
        val maps = emptyMaps()
        // sqrt(0.5 x 0.5) = 0.5, below the 0.6 threshold.
        putFace(maps, 2, 3, score = 0.5f, centre = 0.5f to 0.5f, logSize = 0f to 0f, rightEye = 0f to 0f, leftEye = 0f to 0f)

        assertThat(YuNetDecoder.decode(maps, 64, 64, 1f, 1f)).isEmpty()
    }

    @Test
    fun overlapping_boxes_are_reduced_to_the_best_one() {
        val maps = emptyMaps()
        // Two neighbouring cells whose boxes overlap by 60 percent of their union: the stronger one stays.
        putFace(maps, 2, 3, score = 0.9f, centre = 0.5f to 0.5f, logSize = ln(4f) to ln(4f), rightEye = 0f to 0f, leftEye = 0f to 0f)
        putFace(maps, 2, 4, score = 0.8f, centre = 0.5f to 0.5f, logSize = ln(4f) to ln(4f), rightEye = 0f to 0f, leftEye = 0f to 0f)

        val faces = YuNetDecoder.decode(maps, 64, 64, 1f, 1f)

        assertThat(faces).hasSize(1)
        assertThat(faces.single().score).isWithin(1e-3f).of(0.9f)
    }

    @Test
    fun two_faces_far_apart_are_both_kept() {
        val maps = emptyMaps()
        putFace(maps, 2, 3, score = 0.9f, centre = 0.5f to 0.5f, logSize = ln(4f) to ln(4f), rightEye = 0f to 0f, leftEye = 0f to 0f)
        putFace(maps, 6, 6, score = 0.8f, centre = 0.5f to 0.5f, logSize = ln(4f) to ln(4f), rightEye = 0f to 0f, leftEye = 0f to 0f)

        assertThat(YuNetDecoder.decode(maps, 64, 64, 1f, 1f)).hasSize(2)
    }

    @Test
    fun the_shipped_model_file_is_the_one_whose_hash_is_recorded() {
        // Gradle runs host tests from the module directory, where the asset sits beside the other models.
        val file = File("src/main/assets/${YuNetModel.ASSET_PATH}")
        assertThat(file.isFile).isTrue()
        val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertThat(actual).isEqualTo(YuNetModel.SPEC.sha256)
        assertThat(ModelSpec(YuNetModel.SPEC.id, actual).verified(file.readBytes())).isNotNull()
    }
}
