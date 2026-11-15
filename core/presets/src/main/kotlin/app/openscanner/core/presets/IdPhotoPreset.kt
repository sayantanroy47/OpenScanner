// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.presets

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * One country's rule for an identity photograph (M1 1.20-02, FR-EDT-020): how big the picture is, how much of it the head
 * fills, what is behind the head, and how many kilobytes a portal accepts.
 *
 * The rules are **data, not code** (`core:presets`): they change when a government changes them, and a data pack can be
 * updated without a release. `idphoto-v1.json` holds the set this build ships.
 *
 * A preset names no country in words: [country] is the ISO 3166-1 code and the screen asks the platform for its name in the
 * person's language, so nothing here needs translating.
 */
@Serializable
data class IdPhotoPreset(
    val id: String,
    /** ISO 3166-1 alpha-2, or empty for a rule that belongs to no country (a plain 35 x 45 mm picture). */
    val country: String = "",
    /** What the photograph is for: [KIND_PASSPORT], [KIND_VISA], [KIND_ID] or [KIND_GENERIC]. */
    val kind: String = KIND_PASSPORT,
    val widthMm: Float,
    val heightMm: Float,
    val dpi: Int = DEFAULT_DPI,
    /** The picture's size in pixels. Written out, not computed, because a portal that asks for 600 x 600 means exactly that. */
    val widthPx: Int,
    val heightPx: Int,
    /** The head, crown to chin, as a share of the picture's height: at least [headMinPercent] and at most [headMaxPercent]. */
    val headMinPercent: Int,
    val headMaxPercent: Int,
    /** What is behind the head, as `#RRGGBB`. */
    val background: String = "#FFFFFF",
    /** The most kilobytes the file may be, or 0 for no limit. */
    val maxKb: Int = 0,
    /** The fewest kilobytes the file may be, or 0 for no limit. */
    val minKb: Int = 0,
) {
    val aspect: Float get() = widthPx.toFloat() / heightPx

    /** The head's share of the picture's height that the guide aims for: the middle of the allowed range. */
    val headTarget: Float get() = (headMinPercent + headMaxPercent) / 2f / PERCENT

    /** The background as a packed `0xRRGGBB`; white when the text cannot be read. */
    val backgroundRgb: Int
        get() = if (HEX_COLOUR.matches(background)) background.substring(1).toInt(HEX) else WHITE

    /** The size the millimetres and the resolution give, to check [widthPx] and [heightPx] against. */
    fun pixelsFromMillimetres(): Pair<Int, Int> =
        (widthMm / MM_PER_INCH * dpi).roundToInt() to (heightMm / MM_PER_INCH * dpi).roundToInt()

    companion object {
        const val KIND_PASSPORT = "passport"
        const val KIND_VISA = "visa"
        const val KIND_ID = "id"
        const val KIND_GENERIC = "generic"
        const val DEFAULT_DPI = 300
        const val MM_PER_INCH = 25.4f
        private const val PERCENT = 100f
        private const val HEX = 16
        private const val WHITE = 0xFFFFFF

        /** `#` and six hex digits. A sign or a short form is not a colour this build can paint, so it reads as white (R12a-009). */
        private val HEX_COLOUR = Regex("#[0-9A-Fa-f]{6}")
    }
}

/** The pack as stored: a version, so a newer pack than this build understands can be told apart, and the presets. */
@Serializable
data class IdPhotoPack(val version: Int, val presets: List<IdPhotoPreset>)

/** The presets this build ships (`idphoto-v1.json`). */
object IdPhotoPresets {
    private const val RESOURCE = "presets/idphoto-v1.json"
    const val SUPPORTED_VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    private const val PERCENT_MAX = 100

    /** Reads a pack from its JSON text; presets the text does not describe completely are left out, not guessed. */
    fun parse(text: String): List<IdPhotoPreset> {
        val pack =
            runCatching { json.decodeFromString(IdPhotoPack.serializer(), text) }.getOrNull() ?: return emptyList()
        if (pack.version > SUPPORTED_VERSION) return emptyList()
        return pack.presets.filter {
            it.widthPx > 0 && it.heightPx > 0 && it.dpi > 0 && it.widthMm > 0f && it.heightMm > 0f &&
                it.headMinPercent in 1..it.headMaxPercent && it.headMaxPercent <= PERCENT_MAX
        }
    }

    /** Every preset this build ships, in the order the file lists them. */
    val all: List<IdPhotoPreset> by lazy {
        val stream = IdPhotoPresets::class.java.classLoader?.getResourceAsStream(RESOURCE)
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        parse(text)
    }

    fun byId(id: String): IdPhotoPreset? = all.firstOrNull { it.id == id }
}
