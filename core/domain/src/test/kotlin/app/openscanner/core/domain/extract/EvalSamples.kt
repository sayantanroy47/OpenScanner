// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.engine.ocr.OcrPageResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * One realistic OCR result from `src/test/resources/naming/eval-samples.json`, with what a person reads off it.
 *
 * The samples are invented (fictional issuers, placeholder numbers, no real person's details). Each line is written as the
 * recogniser would report it: its text, the top of its box and its height, as fractions of the page. The expectations are what
 * a reader would say the document's date, issuer and title are, not what the extractor says.
 */
internal class EvalSample(
    val id: String,
    val kind: String,
    val locale: Locale,
    val page: ExtractionPage,
    val expectDate: String?,
    val expectIssuer: String?,
    val expectTitle: String?,
)

internal object EvalSamples {
    private const val RESOURCE = "naming/eval-samples.json"

    fun load(): List<EvalSample> {
        val text = checkNotNull(EvalSamples::class.java.classLoader?.getResource(RESOURCE)) {
            "missing test resource $RESOURCE"
        }.readText()
        return Json.parseToJsonElement(text).jsonArray.map { element -> sample(element.jsonObject) }
    }

    private fun sample(json: JsonObject): EvalSample {
        val id = json.string("id")!!
        val lines = json["lines"]!!.jsonArray.map { line ->
            val parts = line.jsonArray
            ocrLine(
                text = parts[0].jsonPrimitive.content,
                top = parts[1].jsonPrimitive.content.toFloat(),
                height = parts[2].jsonPrimitive.content.toFloat(),
            )
        }
        val expect = json["expect"]!!.jsonObject
        return EvalSample(
            id = id,
            kind = json.string("kind")!!,
            locale = Locale.forLanguageTag(json.string("locale")!!),
            page = ExtractionPage(
                pageId = "page-$id",
                pageIndex = 0,
                text = OcrPageResult(
                    pageId = "page-$id",
                    lines = lines,
                    languageTag = json.string("locale")!!,
                    engine = "fixture",
                    engineVersion = "1",
                ),
            ),
            expectDate = expect.string("date"),
            expectIssuer = expect.string("issuer"),
            expectTitle = expect.string("title"),
        )
    }

    private fun JsonObject.string(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
}

/** The day the fixture was written against, so a year in it means the same thing on every run. */
internal val EVAL_TODAY: java.time.LocalDate = java.time.LocalDate.of(2026, 10, 17)
