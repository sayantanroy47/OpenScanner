// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The non-destructive edit recipe (ADR-0004, ARD §7.4).
 *
 * A page is `original + recipe`. Every edit is a change to this value, so "Reset to original" is
 * just `Recipe()` and no generation loss can accumulate (FR-EDT-007).
 *
 * **Forward compatibility (§3.8).** The core fields are typed. Anything this build does not
 * understand stays in [extraOps] and is written back unchanged, so a document edited by a newer
 * version does not silently lose its edits.
 */
@Serializable
data class Recipe(
    val recipeVersion: Int = RECIPE_VERSION,
    /** Detected (or user-adjusted) page corners in normalised image coordinates. */
    val quad: Quad? = null,
    /**
     * The quad the camera found when the page was captured, kept so "Reset" in the crop editor can go back to it after
     * the user has moved the corners (FR-EDT-001). It never affects a render, so it is not part of [contentHash].
     */
    val capturedQuad: Quad? = null,
    /** 0, 90, 180 or 270 (FR-EDT-003). */
    val rotation: Int = 0,
    /**
     * A small extra turn, in degrees clockwise, that levels the text lines (FR-EDT-003, M1 1.6-10). The deskew estimate
     * writes it; it is applied after the quarter turn, and it is zero for a page with no lines to find.
     */
    val straighten: Float = 0f,
    /** Who set [rotation]; the orientation model only ever writes while this is [RotationSource.AUTO]. */
    val rotationSource: RotationSource = RotationSource.AUTO,
    /** True once the orientation model has looked at this page, so it is not asked again (FR-EDT-003). */
    val orientationChecked: Boolean = false,
    /**
     * True once the text recogniser has turned this page upright, or once a reset ruled that out (A3-003, round 3). The recogniser
     * reads a page in whichever direction its text runs, and when the page reads clearly better turned it turns the page once,
     * while [rotationSource] is still [RotationSource.AUTO]; this flag stops a second reading from turning it again. It never
     * affects a render, so it is not part of [contentHash]; an older build ignores it.
     */
    val textTurnChecked: Boolean = false,
    val pageSize: PageSize = PageSize(),
    val filter: FilterRef = FilterRef(),
    val adjust: Adjustments = Adjustments(),
    /** Versioned, ordered operations this build performed (erase, dewarp, annotations…). */
    val ops: List<RecipeOp> = emptyList(),
    /** Ops written by a newer app version, preserved verbatim (§3.8). */
    val unknownOps: List<JsonObject> = emptyList(),
    /**
     * The camera's focal length when the page was photographed, as a share of the original's long edge (S1-C05, the
     * imaging side's `CameraFocal`), or null when it is not known: an imported picture, a page taken before this was kept,
     * or a camera that does not report it. The straighten step gives the page its true shape from it instead of guessing
     * the focal length from the page's own corners (median aspect error 1.7 % -> 0.4 % on SmartDoc's A4 pages). A share of
     * the long edge does not change when the original is decoded smaller or turned upright, so it is recorded once, at the
     * shutter. It is not an edit, so it is not part of [isPristine]; it changes the render, so it is part of [contentHash].
     */
    val focalOfLongEdge: Float? = null,
) {
    companion object {
        const val RECIPE_VERSION: Int = 1
    }

    /** True when nothing has been changed from the captured original. */
    val isPristine: Boolean
        get() = quad == capturedQuad && rotation == 0 && filter.isDefault && adjust.isDefault &&
            ops.isEmpty() && pageSize.isDefault && unknownOps.isEmpty()

    /** True when this recipe carries edits from a newer app version (§3.8). */
    val editedByNewerVersion: Boolean get() = unknownOps.isNotEmpty()

    /**
     * A stable hash of everything that affects rendering. Used as the render cache key together
     * with the original's hash and the engine version (ARD §7.4).
     *
     * Deliberately hand-rolled rather than `hashCode()` so it stays stable across releases and
     * across processes.
     */
    fun contentHash(): String {
        val sb = StringBuilder(128)
        sb.append("v").append(recipeVersion)
        sb.append("|r").append(rotation).append('/').append(straighten)
        quad?.let { sb.append("|q").append(it.contentHash()) }
        // Only when known, so every recipe without it keeps the hash (and the cached render) it had before the field existed.
        focalOfLongEdge?.let { sb.append("|k").append(it.rounded()) }
        sb.append("|p").append(pageSize.key())
        sb.append("|f").append(filter.id).append(':').append(filter.strength.rounded())
        sb.append("|a").append(adjust.key())
        ops.forEachIndexed { i, op ->
            // The parameters are sorted and flattened by hand rather than delegated to `toString`,
            // because a map's iteration order is not part of its contract and a hash that moved with it
            // would invalidate every cached render for no reason.
            val parameters = op.parameters.toSortedMap()
                .entries
                .joinToString(",") { (key, value) -> "$key=$value" }
            sb.append("|o").append(i)
                .append(':').append(op.op)
                .append(':').append(op.version)
                .append(':').append(parameters)
        }
        // The in-memory place marker is not part of the operation, so it does not move the hash (or the cached render).
        unknownOps.forEach { sb.append("|u").append(JsonObject(it - RecipeCodec.POSITION_KEY).toString().hashCode()) }
        return sb.toString().sha256Hex()
    }
}

private fun Float.rounded(): String =
    (kotlin.math.round(this * 10_000f) / 10_000f).toString()

private fun String.sha256Hex(): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    return digest.digest(toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/**
 * Four corners in normalised `[0,1]` image coordinates, clockwise from the top-left, as the user
 * sees the page (top-left, top-right, bottom-right, bottom-left).
 */
@Serializable
data class Quad(
    val topLeft: Point,
    val topRight: Point,
    val bottomRight: Point,
    val bottomLeft: Point,
) {
    val points: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /** The eight floats the native boundary passes around (ARD §8). */
    fun toFloats(): FloatArray = floatArrayOf(
        topLeft.x, topLeft.y,
        topRight.x, topRight.y,
        bottomRight.x, bottomRight.y,
        bottomLeft.x, bottomLeft.y,
    )

    fun contentHash(): String = points.joinToString(",") { "${it.x.rounded()}:${it.y.rounded()}" }

    companion object {
        /** The full frame: what "Full" in the crop editor resets to (FR-EDT-001). */
        val FULL = Quad(
            topLeft = Point(0f, 0f),
            topRight = Point(1f, 0f),
            bottomRight = Point(1f, 1f),
            bottomLeft = Point(0f, 1f),
        )

        fun fromFloats(values: FloatArray): Quad {
            require(values.size == 8) { "A quad is eight floats, got ${values.size}" }
            return Quad(
                topLeft = Point(values[0], values[1]),
                topRight = Point(values[2], values[3]),
                bottomRight = Point(values[4], values[5]),
                bottomLeft = Point(values[6], values[7]),
            )
        }
    }
}

@Serializable
data class Point(val x: Float, val y: Float)

/** Output page geometry (ARD §7.4 `pageSize`). */
@Serializable
data class PageSize(
    val preset: PaperPreset = PaperPreset.AUTO,
    val fit: PageFit = PageFit.CONTAIN,
    val marginMm: Float = 0f,
    /** The sheet's width for [PaperPreset.CUSTOM], in millimetres; ignored for every other preset. */
    val customWidthMm: Float = 0f,
    /** The sheet's height for [PaperPreset.CUSTOM], in millimetres; ignored for every other preset. */
    val customHeightMm: Float = 0f,
) {
    val isDefault: Boolean get() = preset == PaperPreset.AUTO && fit == PageFit.CONTAIN && marginMm == 0f

    /** The sheet's width in portrait: the preset's own, or the custom size the user typed. 0 for Auto. */
    val widthMm: Float get() = if (preset == PaperPreset.CUSTOM) customWidthMm else preset.widthMm

    /** The sheet's height in portrait. 0 for Auto. */
    val heightMm: Float get() = if (preset == PaperPreset.CUSTOM) customHeightMm else preset.heightMm

    /** True when this names a sheet: Auto, and a custom size with a zero side, do not. */
    val hasSheet: Boolean get() = widthMm > 0f && heightMm > 0f

    fun key(): String = "$preset/$fit/$marginMm/$customWidthMm/$customHeightMm"
}

@Serializable
enum class PaperPreset(val id: String, val widthMm: Float, val heightMm: Float) {
    AUTO("auto", 0f, 0f),
    A3("a3", 297f, 420f),
    A4("a4", 210f, 297f),
    A5("a5", 148f, 210f),
    LETTER("letter", 215.9f, 279.4f),
    LEGAL("legal", 215.9f, 355.6f),
    ID1("id1", 85.6f, 54f),

    /** A size the user typed; its dimensions live in [PageSize.customWidthMm] and [PageSize.customHeightMm]. */
    CUSTOM("custom", 0f, 0f),
    ;

    companion object {
        fun fromId(id: String): PaperPreset = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

@Serializable
enum class PageFit {
    CONTAIN,
    COVER,
    STRETCH,
}

/** Which filter a page uses, by registry id (ADR-0014 `FilterSpec`). */
@Serializable
data class FilterRef(
    val id: String = FilterIds.AUTO,
    /** 0…1, where 1 is the filter's full effect. */
    val strength: Float = 1f,
    /** True for the 1-bit (true black and white) variant of the B&W filters (FR-EDT-004). */
    val oneBit: Boolean = false,
) {
    val isDefault: Boolean get() = id == FilterIds.AUTO && strength == 1f && !oneBit
}

/** Filter ids are stable strings so recipes survive renames of the implementation. */
object FilterIds {
    const val ORIGINAL = "original"
    const val AUTO = "auto"
    const val MAGIC_COLOR = "magic_color"
    const val GRAYSCALE = "grayscale"
    const val BLACK_AND_WHITE = "bw"
    const val LIGHTEN = "lighten"
    const val ECO = "eco"
    const val WHITEBOARD = "whiteboard"
    const val RECEIPT = "receipt"
    const val ID_CARD = "id_card"
}

/**
 * The ids of the operations a recipe may carry (M1 1.17), so a capture mode and the editor can name one without depending on
 * the module that runs it. The parameters of each are described by its schema in `core/domain: ops`.
 */
object RecipeOpIds {
    /** Straightens the lines of a curved page. */
    const val DEWARP = "dewarp"

    /** Paints the fingers that hold a page out of its margins. */
    const val FINGER_REMOVAL = "finger_removal"

    /** Brings back the ink of a faded page and flattens its paper. */
    const val FADED_RESTORE = "faded_restore"

    /** Removes one printing colour (a form's red boxes, a ruled blue line) and keeps the black. */
    const val COLOR_DROPOUT = "color_dropout"

    /** Removes ruled lines and graph-paper grids and keeps the writing. */
    const val GRID_REMOVAL = "grid_removal"

    /** Crops to the content, evens the margin and optionally fits a sheet's proportions. */
    const val NORMALIZE_PAGE = "normalize_page"

    /** Paints out what the eraser brush rubbed over, from the paper around it. */
    const val INPAINT = "inpaint"

    /** Pixelates or blurs what the blur brush rubbed over, so a name or a figure cannot be read (FR-EDT-018). */
    const val BLUR = "blur"

    /** Writes the time (and place) an evidence page was taken into its corner. */
    const val STAMP = "stamp"
}

/** Slider adjustments (FR-EDT-005). All are additive in `[-1, 1]` except [detail]. */
@Serializable
data class Adjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    /** 0…1 amount of local detail enhancement. */
    val detail: Float = 0f,
    val shadowRemoval: Boolean = false,
    val paperWhitening: Boolean = false,
    val whiteBalance: Boolean = false,
) {
    val isDefault: Boolean
        get() = brightness == 0f && contrast == 0f && detail == 0f &&
            !shadowRemoval && !paperWhitening && !whiteBalance

    fun key(): String = "$brightness/$contrast/$detail/$shadowRemoval/$paperWhitening/$whiteBalance"
}

/**
 * One versioned entry in the ordered op list (ADR-0014 `RecipeOp`).
 *
 * Each op carries its own type discriminator and version, so `cleanup: [{op: "erase"}]` from the
 * ARD's example and any future op can be added without changing the recipe's core fields.
 */
@Serializable
data class RecipeOp(
    val op: String,
    val version: Int = 1,
    val parameters: Map<String, String> = emptyMap(),
)

/**
 * Reads and writes a recipe as JSON, keeping any op types this build does not implement instead of
 * failing, so a document edited by a newer version survives a round-trip (§3.8).
 */
object RecipeCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    /** The recipe [text] holds; text that holds nothing this build can read gives an empty recipe (see [decodeOrNull]). */
    fun decode(text: String?): Recipe = decodeOrNull(text) ?: Recipe()

    /**
     * The recipe [text] holds, or null when there is text and none of it can be read. [decode] reads that as an empty recipe,
     * which is right for showing a page. A write must not store that empty recipe over the text, because the edits in it would
     * be lost for good.
     */
    fun decodeOrNull(text: String?): Recipe? {
        if (text.isNullOrBlank()) return Recipe()
        val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        // An operation's parameters are text in this build. A newer build, or another tool, may write a number or a flag
        // (`"strength": 0.5`); read as it is, that one value would make the whole recipe fail to decode and every edit on
        // the page vanish. So each parameter is read as the text it spells, and a recipe that still will not decode keeps
        // what does: the page's crop, turn and filter, with the operations set aside as unknown.
        val root = parsed.withTextParameters()
        val typed = runCatching { json.decodeFromJsonElement(Recipe.serializer(), root) }
            .recoverCatching { json.decodeFromJsonElement(Recipe.serializer(), JsonObject(root - "ops")) }
            .getOrNull() ?: return null
        // Each preserved operation remembers its place in the stored list, so [encode] can put it back there (R14c-018): operations
        // apply in list order, and one moved to the end would render the page differently from the build that wrote it.
        val preserved = (root["ops"] as? JsonArray)
            ?.mapIndexedNotNull { index, element -> (element as? JsonObject)?.let { index to it } }
            ?.filterNot { (_, candidate) ->
                val name = candidate["op"]?.let { element ->
                    runCatching { element.jsonPrimitive.content }.getOrNull()
                }
                name != null && typed.ops.any { it.op == name }
            }
            ?.map { (index, op) -> JsonObject(op + (POSITION_KEY to JsonPrimitive(index))) }
            .orEmpty()
        return typed.copy(unknownOps = preserved)
    }

    /** This recipe with every operation parameter written as a string, whatever it was. */
    private fun JsonObject.withTextParameters(): JsonObject {
        val ops = this["ops"] as? JsonArray ?: return this
        val fixed = ops.map { element ->
            val op = element as? JsonObject ?: return@map element
            val parameters = op["parameters"] as? JsonObject ?: return@map op
            val text = parameters.mapValues { (_, value) ->
                if (value is JsonPrimitive && value.isString) value else JsonPrimitive(value.toString().trim('"'))
            }
            JsonObject(op + mapOf("parameters" to JsonObject(text)))
        }
        return JsonObject(this + mapOf("ops" to JsonArray(fixed)))
    }

    fun encode(recipe: Recipe): String {
        val element = json.encodeToJsonElement(Recipe.serializer(), recipe.copy(unknownOps = emptyList()))
        val root = element as? JsonObject ?: return json.encodeToString(Recipe.serializer(), recipe)
        val knownOps = (root["ops"] as? JsonArray)?.toList().orEmpty()
        val merged = JsonObject(root + mapOf("ops" to JsonArray(mergeOps(knownOps, recipe.unknownOps))))
        return json.encodeToString(JsonObject.serializer(), merged)
    }

    /**
     * The key under which a preserved operation carries its index in the stored list, while it is held in memory. It is never written:
     * [encode] takes it off, and [Recipe.contentHash] leaves it out.
     */
    internal const val POSITION_KEY: String = "__position"

    /**
     * [known] with each of [unknown] put back at the index it was read from (R14c-018), in order of those indices, so a newer build's
     * operation keeps its place among the others. One with no index (made in memory), or whose index is past the end, goes last.
     */
    private fun mergeOps(known: List<JsonElement>, unknown: List<JsonObject>): List<JsonElement> {
        if (unknown.isEmpty()) return known
        val result = known.toMutableList()
        val placed = unknown.map { op -> op[POSITION_KEY]?.let { runCatching { it.jsonPrimitive.content.toInt() }.getOrNull() } to op }
        placed.filter { it.first != null }.sortedBy { it.first }.forEach { (index, op) ->
            result.add(index!!.coerceIn(0, result.size), JsonObject(op - POSITION_KEY))
        }
        placed.filter { it.first == null }.forEach { (_, op) -> result.add(op) }
        return result
    }
}

/** Who decided a page's rotation (FR-EDT-003): a person's choice is never overwritten by a model's guess. */
@Serializable
enum class RotationSource {
    /** The orientation model, or nobody yet. */
    AUTO,

    /** The user turned the page. */
    USER,
}
