// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.flags

/**
 * A feature flag (ADR-0014).
 *
 * @param stage DEV flags exist only in debug builds and are stripped from release; BETA flags are off
 *   by default and switchable in the debug drawer; STABLE flags are on and are deleted soon after.
 */
data class FeatureFlag(
    val key: String,
    val default: Boolean,
    val stage: Stage,
    val description: String = "",
) {
    enum class Stage {
        DEV,
        BETA,
        STABLE,
        ;

        /** True when the flag is even compiled into a release build. */
        val existsInRelease: Boolean get() = this != DEV
    }
}

/**
 * Every flag the app knows. Flags are declared here once and read through `FlagStore`; nothing else
 * hard-codes a key.
 */
object Flags {
    val AGSL_FILTER_PREVIEW = FeatureFlag(
        key = "agsl_filter_preview",
        default = true,
        stage = FeatureFlag.Stage.BETA,
        description = "AGSL preview shader on API 33+; a downscaled native render otherwise (FR-EDT-004).",
    )

    val SIZE_OPTIMIZER = FeatureFlag(
        key = "size_optimizer",
        default = true,
        stage = FeatureFlag.Stage.STABLE,
        description = "\"Fit under X\" size presets (FR-PDF-005).",
    )

    val all: List<FeatureFlag> =
        listOf(AGSL_FILTER_PREVIEW, SIZE_OPTIMIZER)

    /** The flags that exist in this build: DEV flags are only present in debug builds. */
    val available: List<FeatureFlag> = all.filter { it.stage.existsInRelease || BuildFlags.isDebug }

    private val byKey = all.associateBy { it.key }

    fun find(key: String): FeatureFlag? = byKey[key]
}
