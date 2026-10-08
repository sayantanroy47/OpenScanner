// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.TextRecognizer
import kotlinx.coroutines.withContext

/**
 * Text recognition with PaddleOCR's PP-OCRv5 mobile models on ONNX Runtime (FR-OCR-001, M1 1.8-02).
 *
 * The page is decoded from the render's JPEG (the recogniser reads the render, never the original), run through
 * [PaddlePipeline], and handed back as an [OcrOutcome]. The three model files - detector, recogniser, dictionary - are
 * found through [readFile] so the app supplies assets and a test supplies files; each is hash-checked when first loaded
 * (D4), and a file that does not match is a clear failure rather than a crash in native code.
 *
 * Only one set of models is wired in here: the Latin-script recogniser, which reads English, German, French, Spanish and
 * the other languages of the Latin alphabet with their accents. A request that asks only for other scripts is told so
 * ([OcrOutcome.Failed] with `ocr_language_unavailable`) rather than being read with the wrong dictionary and returning
 * confident nonsense; the packs that carry those scripts arrive with task 1.9.
 */
class PaddleRecognizer(
    private val runtime: OrtRuntime,
    private val dispatchers: AppDispatchers,
    private val readFile: (String) -> ByteArray,
    private val maxEdgePx: Int = MAX_EDGE_PX,
) : TextRecognizer {
    override val engine: String = ENGINE
    override val engineVersion: String = ENGINE_VERSION

    @Volatile
    private var failure: String? = null

    override val isAvailable: Boolean get() = failure == null

    override val supportedLanguages: Set<String> = LATIN_LANGUAGES

    private val pipeline: PaddlePipeline by lazy {
        val dictionary = String(readFile(DICTIONARY_PATH), Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        PaddlePipeline(
            detector = DbDetector(runtime, { readFile(DETECTOR_PATH) }, DETECTOR_SPEC),
            recogniser = CtcRecogniser(runtime, { readFile(RECOGNISER_PATH) }, RECOGNISER_SPEC, dictionary),
        )
    }

    override suspend fun recognize(request: OcrRequest): OcrOutcome {
        val tag = request.languageTags.firstOrNull { it.baseLanguage() in LATIN_LANGUAGES }
            ?: if (request.languageTags.isEmpty()) DEFAULT_TAG else null
        if (tag == null) return OcrOutcome.Failed("ocr_language_unavailable")
        return withContext(dispatchers.default) {
            try {
                val bitmap = UprightBitmap.decode(request.jpeg, maxEdgePx)
                    ?: return@withContext OcrOutcome.Failed("ocr_image_unreadable")
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val image = PixelImage(bitmap.width, bitmap.height, pixels)
                bitmap.recycle()

                val result = pipeline.recognise(image, request.pageId, tag, engine, engineVersion)
                if (result.isEmpty) OcrOutcome.NoText else OcrOutcome.Recognised(result)
            } catch (t: Throwable) {
                // A model that does not match its hash, a native failure, an out-of-memory: none of them is a page with
                // no text, and none may take the camera or the pipeline down with it.
                if (t is app.openscanner.engine.ml.onnx.ModelIntegrityException) failure = "ocr_model_corrupt"
                OcrOutcome.Failed("ocr_failed", t)
            }
        }
    }

    private fun String.baseLanguage() = substringBefore('-').substringBefore('_').lowercase()

    companion object {
        const val ENGINE = "paddleocr"
        const val ENGINE_VERSION = "pp-ocrv5-mobile-latin-1"
        const val DEFAULT_TAG = "en"

        const val DETECTOR_PATH = "models/ocr/det_v5_mobile.onnx"
        const val RECOGNISER_PATH = "models/ocr/latin/rec_latin_v5_mobile.onnx"
        const val DICTIONARY_PATH = "models/ocr/latin/dict_latin_v5.txt"

        /** PaddlePaddle/PP-OCRv5_mobile_det_onnx, Apache-2.0 (docs/models.md). */
        val DETECTOR_SPEC = ModelSpec(
            id = "ppocrv5_mobile_det",
            sha256 = "a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d",
        )

        /** PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx, Apache-2.0 (docs/models.md). */
        val RECOGNISER_SPEC = ModelSpec(
            id = "ppocrv5_mobile_rec_latin",
            sha256 = "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
        )

        /** The long side the page is decoded at: a bit above A4 at 200 dpi, which is what a render is. */
        const val MAX_EDGE_PX = 2600

        /** The languages of the Latin alphabet the bundled recogniser's dictionary covers. */
        val LATIN_LANGUAGES: Set<String> = setOf(
            "en", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "no", "nb", "nn", "fi", "is", "pl", "cs", "sk", "sl",
            "hr", "bs", "sq", "hu", "ro", "tr", "id", "ms", "vi", "ca", "gl", "eu", "ga", "cy", "mt", "lt", "lv", "et",
            "af", "sw", "tl", "fil", "la", "eo",
        )
    }
}
