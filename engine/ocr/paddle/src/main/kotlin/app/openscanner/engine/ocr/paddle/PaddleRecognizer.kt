// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.TextRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * One recognition model the engine can read with: a script's recogniser and its dictionary (M1 1.9-09).
 *
 * The Latin one ships in the app; the others are language packs the person installed. The engine does not know which is
 * which - it is handed a list - so adding a script is a pack, not a code change.
 */
class RecModel(
    /** A stable id: the pack's (`cyrillic`), or `latin` for the bundled model. */
    val id: String,
    /** The language subtags the model reads. */
    val languages: Set<String>,
    /** The file's id and the SHA-256 it must have, checked every time it is loaded. */
    val spec: ModelSpec,
    val readModel: () -> ByteArray,
    /** One character per entry, read only when the model is first used. */
    val readDictionary: () -> List<String>,
)

/**
 * Text recognition with PaddleOCR's PP-OCRv5 mobile models on ONNX Runtime (FR-OCR-001, M1 1.8-02, 1.9-09).
 *
 * The page is decoded from the render's JPEG (the recogniser reads the render, never the original), run through
 * [PaddlePipeline], and handed back as an [OcrOutcome]. **One detector serves every script** (it finds lines, whatever
 * they say); the *recogniser* is chosen per request from the models available - the bundled Latin one, plus every language
 * pack that is installed - by the first language in the request that one of them reads.
 *
 * A request that asks only for languages no installed model reads is told so ([OcrOutcome.Failed] with
 * `ocr_language_unavailable`) rather than being read with the wrong dictionary and returning confident nonsense. Each
 * model file is hash-checked when first loaded (D4), and a file that does not match is a clear failure rather than a
 * crash in native code.
 */
class PaddleRecognizer(
    private val runtime: OrtRuntime,
    private val dispatchers: AppDispatchers,
    private val readFile: (String) -> ByteArray,
    /** The models installed beyond the bundled Latin one, asked afresh on every request so an install takes effect at once. */
    private val installed: () -> List<RecModel> = { emptyList() },
    private val maxEdgePx: Int = MAX_EDGE_PX,
    /** The longest side the text detector is shown; a Lite phone shows it less (M1 1.24-01). */
    private val detectorLongSide: Int = DETECTOR_LONG_SIDE,
    /** The most pixels the detector runs at once; a larger picture is run in bands (M1 1.24-02). */
    private val detectorRunPixels: Long = Long.MAX_VALUE,
    /** How many lines the recogniser reads in one run; a Lite phone reads fewer (M1 1.24-01). */
    private val recognitionBatch: Int = RECOGNITION_BATCH,
) : TextRecognizer {
    override val engine: String = ENGINE
    override val engineVersion: String = ENGINE_VERSION

    @Volatile
    private var failure: String? = null

    override val isAvailable: Boolean get() = failure == null

    override val supportedLanguages: Set<String> get() = models().flatMapTo(HashSet()) { it.languages }

    private val latin = RecModel(
        id = LATIN_ID,
        languages = LATIN_LANGUAGES,
        spec = RECOGNISER_SPEC,
        readModel = { readFile(RECOGNISER_PATH) },
        readDictionary = { String(readFile(DICTIONARY_PATH), Charsets.UTF_8).lines().filter { it.isNotEmpty() } },
    )

    private fun models(): List<RecModel> = listOf(latin) + installed()

    private val detector: DbDetector by lazy {
        DbDetector(
            runtime,
            { readFile(DETECTOR_PATH) },
            DETECTOR_SPEC,
            longSide = detectorLongSide,
            maxRunPixels = detectorRunPixels,
        )
    }

    private val pipelines = HashMap<String, PaddlePipeline>()

    /** The runtime's session id of each pipeline's model, so letting go of a pipeline can let go of its native session too. */
    private val sessionIds = HashMap<String, String>()

    /** A model's pipeline is keyed by its id and its hash, so a pack replaced under the same id gets a pipeline of its own. */
    private fun pipelineKey(model: RecModel): String = model.id + ":" + model.spec.sha256

    @Synchronized
    private fun pipelineFor(model: RecModel): PaddlePipeline = pipelines.getOrPut(pipelineKey(model)) {
        sessionIds[pipelineKey(model)] = model.spec.id
        PaddlePipeline(
            detector = detector,
            recogniser = CtcRecogniser(
                runtime, model.readModel, model.spec, model.readDictionary(), batchSize = recognitionBatch,
            ),
            // Only the bundled Latin model's nonsense on other scripts was measured (round 4, O2); a pack's reading is kept as read.
            judgesScript = model.id == LATIN_ID,
        )
    }

    /**
     * Lets go of the pipelines of models that are no longer installed, and of their native sessions. A removed pack, or one
     * replaced under its id, would otherwise keep its dictionary, its recogniser and its ONNX session for the life of the
     * process.
     */
    @Synchronized
    private fun forgetPipelinesExcept(available: List<RecModel>) {
        val live = available.mapTo(HashSet()) { pipelineKey(it) }
        for (key in pipelines.keys.filter { it !in live }) {
            pipelines.remove(key)
            sessionIds.remove(key)?.let { runtime.evict(it) }
        }
    }

    override suspend fun recognize(request: OcrRequest): OcrOutcome {
        val (model, tag) = choose(request.languageTags)
            ?: return OcrOutcome.Failed("ocr_language_unavailable")
        return withContext(dispatchers.default) {
            try {
                val bitmap = UprightBitmap.decode(request.jpeg, maxEdgePx)
                    ?: return@withContext OcrOutcome.Failed("ocr_image_unreadable")
                // The bitmap is given back whether or not its pixels could be read: a failed read must not hold a page-sized bitmap.
                val image = try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    PixelImage(bitmap.width, bitmap.height, pixels)
                } finally {
                    bitmap.recycle()
                }

                val region = request.region?.takeIf { it.isValid }
                // Asked between the stages of the pipeline, so a cancelled request stops at the next stage instead of running on.
                val checkCancelled: () -> Unit = { ensureActive() }
                val read = { using: RecModel, usingTag: String ->
                    val pipeline = pipelineFor(using)
                    if (region != null) {
                        pipeline.recogniseRegion(image, region, request.pageId, usingTag, engine, engineVersion, checkCancelled)
                    } else {
                        pipeline.recognise(image, request.pageId, usingTag, engine, engineVersion, checkCancelled)
                    }
                }
                var result = read(model, tag)
                if (result.unreadScript != null) {
                    // The page is in a script the first language's model does not read (round 4, O2). Another language the person
                    // asked for may have a model that does, so each of those is tried in turn; the first that reads text wins. The
                    // unread result records the languages tried, so adding a language later reads the page again.
                    for ((other, otherTag) in others(request.languageTags, model)) {
                        val again = read(other, otherTag)
                        if (!again.isEmpty) {
                            result = again
                            break
                        }
                    }
                    result.unreadScript?.let { unread ->
                        result = result.copy(unreadScript = unread.copy(languages = request.languageTags))
                    }
                }
                // A page in an unread script is not a page with no text: it is handed back, without lines, so it is recorded as such.
                if (result.isEmpty && result.unreadScript == null) OcrOutcome.NoText else OcrOutcome.Recognised(result)
            } catch (cancelled: CancellationException) {
                // A cancelled run is not a failed page: it must reach the coroutine that cancelled it.
                throw cancelled
            } catch (t: Throwable) {
                // A model that does not match its hash, a native failure, an out-of-memory: none of them is a page with
                // no text, and none may take the camera or the pipeline down with it.
                if (t is ModelIntegrityException && t.modelId == model.spec.id) failure = failureFor(model)
                // A native library that will not load is not going to load on the next page either: the engine says so, rather
                // than offering OCR and failing every page (isAvailable is the contract for "no recogniser in this build").
                if (t is LinkageError) failure = "ocr_runtime_unavailable"
                OcrOutcome.Failed("ocr_failed", t)
            }
        }
    }

    /** Only the bundled models make the whole engine unavailable; a bad installed pack is that pack's problem. */
    private fun failureFor(model: RecModel): String? = if (model.id == LATIN_ID) "ocr_model_corrupt" else failure

    /** The first requested language some model reads, with the model; no tags at all means the default (English). */
    private fun choose(tags: List<String>): Pair<RecModel, String>? {
        val available = models()
        forgetPipelinesExcept(available)
        val wanted = tags.ifEmpty { listOf(DEFAULT_TAG) }
        for (tag in wanted) {
            val language = tag.substringBefore('-').substringBefore('_').lowercase()
            // The newest-installed pack wins over the bundled one only for a language the bundled one does not read.
            available.firstOrNull { language in it.languages }?.let { return it to tag }
        }
        return null
    }

    /** The models other than [read] that read one of [tags], each with the first tag it reads, in the order the tags are asked. */
    private fun others(tags: List<String>, read: RecModel): List<Pair<RecModel, String>> {
        val available = models()
        val found = LinkedHashMap<String, Pair<RecModel, String>>()
        for (tag in tags) {
            val language = tag.substringBefore('-').substringBefore('_').lowercase()
            val model = available.firstOrNull { language in it.languages } ?: continue
            if (model.id != read.id && model.id !in found) found[model.id] = model to tag
        }
        return found.values.toList()
    }

    companion object {
        const val ENGINE = "paddleocr"
        // 3: words carry alternatives and the page a sharpness (M1 1.21); a page read by 2 is read again by the backfill.
        // 4: a page upside down or on its side is read the right way round, and lines with no letter or digit are dropped (A3-001,
        // A3-002, round 3): pages read by 3 may hold nonsense from a turned page, so the backfill reads them again.
        // 5: line boxes sized as PaddleOCR sizes them, and short items in boxes taller than wide read upright (round 4, O1): pages
        // read by 4 lost single figures and read more words wrongly, so the backfill reads them again.
        const val ENGINE_VERSION = "pp-ocrv5-mobile-5"
        const val DEFAULT_TAG = "en"
        const val LATIN_ID = "latin"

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
        const val DETECTOR_LONG_SIDE = DbDetector.DEFAULT_LONG_SIDE
        const val RECOGNITION_BATCH = CtcRecogniser.DEFAULT_BATCH

        /**
         * The languages of the Latin alphabet the bundled recogniser's dictionary covers. Vietnamese is not here: its tone marks
         * are Latin Extended Additional letters, which the dictionary does not have (A3b-007), so a Vietnamese request is
         * refused as unavailable rather than read with the tones dropped.
         */
        val LATIN_LANGUAGES: Set<String> = setOf(
            "en", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "no", "nb", "nn", "fi", "is", "pl", "cs", "sk", "sl",
            "hr", "bs", "sq", "hu", "ro", "tr", "id", "ms", "ca", "gl", "eu", "ga", "cy", "mt", "lt", "lv", "et",
            "af", "sw", "tl", "fil", "la", "eo",
        )
    }
}
