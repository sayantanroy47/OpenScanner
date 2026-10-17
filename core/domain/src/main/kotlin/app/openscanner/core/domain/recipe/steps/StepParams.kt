// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe.steps

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/*
 * Readers for a step's parameters (phase 5.5). A parameter that is absent reads as null, and one of the wrong kind also reads as null:
 * the executor's `validate` names the problem before a run, so a run never reads a value it has not checked.
 */

/** The text of parameter [key], or null when it is absent or not a string. */
internal fun JsonObject.stringParam(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The whole number of parameter [key], or null when it is absent or not a whole number. */
internal fun JsonObject.intParam(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

/** The true or false of parameter [key], or [default] when it is absent or not a boolean. */
internal fun JsonObject.flagParam(key: String, default: Boolean): Boolean =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: default

/** The reason parameter [key] is not one of [options], or null when it is absent or is one of them. */
internal fun JsonObject.choiceProblem(key: String, options: List<String>): String? {
    if (this[key] == null) return null
    val value = stringParam(key) ?: return "$key must be text"
    return if (value in options) null else "$key must be one of ${options.joinToString(", ")}"
}

/** The reason whole-number parameter [key] is outside [min]..[max], or null when it is absent or in range. */
internal fun JsonObject.rangeProblem(key: String, min: Int, max: Int): String? {
    if (this[key] == null) return null
    val value = intParam(key) ?: return "$key must be a whole number"
    return if (value in min..max) null else "$key must be between $min and $max"
}
