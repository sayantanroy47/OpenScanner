// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.architecture

import org.junit.Test
import kotlin.test.assertTrue

/**
 * ADR-0015's layering rules, checked against source (M1 plan 1.1-06).
 *
 * These are the half of the architecture that a dependency check cannot see. `checkModuleGraph` proves
 * a module does not *depend* on something it should not; these prove its *code* does not reach for it
 * anyway — through a colour literal, a raw socket, or an Android type in a pure engine contract.
 *
 * Each rule collects its offenders and then asserts the list is empty, so a failure prints every
 * offending file and line rather than only the first. The message names the decision the rule enforces,
 * because "found 3 violations" tells a reader nothing about what to do.
 */
class LayeringTest {
    @Test
    fun `only the design system names a colour`() {
        // ADR-0015: a screen reads `OsTheme.colors`. A literal in a feature is a theme that cannot be
        // changed in one place, which is the entire point of the token layer.
        //
        // The rule cannot tell a *chrome* colour from a **content** colour, and the difference matters.
        // A filter's swatch is a two-tone sample of what the filter does to a photograph — the filter's
        // palette, not the app's — so it belongs with the filter and not in `ColorTokens`. Exactly one
        // file is in that position, and the plan replaces it: task 1.6-06 swaps those swatches for real
        // downscaled thumbnails. The exception is named below, and
        // `the colour exception is still needed` fails the moment it stops being true.
        val offenders = ProjectShape.productionScope()
            .files
            .filter { file ->
                ProjectShape.moduleOf(file.path)?.let { it != ":core:designsystem" } == true &&
                    ALLOWED_COLOUR_FILES.none { allowed -> file.path.replace('\\', '/').endsWith(allowed) }
            }
            .flatMap { file ->
                file.text.lineSequence().withIndex()
                    .filter { (_, line) -> COLOR_LITERAL.containsMatchIn(line) }
                    .map { (index, line) -> "${file.path}:${index + 1}: ${line.trim()}" }
                    .toList()
            }

        assertTrue(
            offenders.isEmpty(),
            "A colour literal belongs in `core:designsystem`'s token layer, not in a screen " +
                "(ADR-0015). Read `OsTheme.colors` instead. Found:\n${offenders.joinToString("\n")}",
        )
    }

    @Test
    fun `the colour exception is still needed`() {
        // An allowlist that outlives its reason is how a rule quietly stops enforcing anything. This
        // fails if the excepted file no longer needs the exception, so the list cannot rot.
        val stillOffending = ALLOWED_COLOUR_FILES.filter { suffix ->
            ProjectShape.productionScope().files
                .filter { it.path.replace('\\', '/').endsWith(suffix) }
                .any { COLOR_LITERAL.containsMatchIn(it.text) }
        }

        assertTrue(
            stillOffending == ALLOWED_COLOUR_FILES,
            "These files no longer name a colour literal, so they must come out of " +
                "ALLOWED_COLOUR_FILES: ${ALLOWED_COLOUR_FILES - stillOffending.toSet()}",
        )
    }

    @Test
    fun `only the design system names a font family`() {
        // Same reasoning as the colour rule: `TypeTokens` owns the family, and a screen that names one
        // has invented a second type scale.
        val offenders = ProjectShape.productionScope()
            .files
            .filter { file -> ProjectShape.moduleOf(file.path)?.let { it != ":core:designsystem" } == true }
            .flatMap { file ->
                val offending = buildList {
                    file.imports
                        .filter { it.name.startsWith("androidx.compose.ui.text.font.") }
                        .forEach { add("${file.path}: imports ${it.name}") }
                    if (FONT_FAMILY.containsMatchIn(file.text)) {
                        add("${file.path}: names a FontFamily")
                    }
                }
                offending
            }

        assertTrue(
            offenders.isEmpty(),
            "The type scale lives in `core:designsystem`'s `TypeTokens` (ADR-0015). Found:\n" +
                offenders.joinToString("\n"),
        )
    }

    @Test
    fun `only the security module reaches the network`() {
        // FR-SEC-002 and NFR-PRIV-001: every request goes through `EgressClient`, which is what makes
        // the ledger complete rather than aspirational. A `java.net` import anywhere else is a request
        // the ledger cannot see.
        val offenders = ProjectShape.productionScope()
            .files
            .filter { file -> ProjectShape.moduleOf(file.path)?.let { it != ":core:security" } == true }
            .flatMap { file ->
                file.imports
                    .filter { import -> NETWORK_IMPORTS.any { import.name.startsWith(it) } }
                    .map { "${file.path}: imports ${it.name}" }
            }

        assertTrue(
            offenders.isEmpty(),
            "Every network request goes through `core:security`'s `EgressClient`, so the ledger can " +
                "record it (FR-SEC-002, NFR-PRIV-001). Found:\n${offenders.joinToString("\n")}",
        )
    }

    @Test
    fun `an engine contract does not name an Android type`() {
        // ARD section 5.2 rule 2: an engine is pure, so it can run on the host JVM. The eval lane
        // (1.1-22) depends on this — a `Bitmap` in a detector's signature would make the detector
        // untestable off-device, and off-device is where the detection-rate measurement happens.
        val offenders = ProjectShape.productionScope()
            .files
            .filter { file ->
                val module = ProjectShape.moduleOf(file.path)
                module != null && module.startsWith(":engine:") && module.endsWith(":api")
            }
            .flatMap { file ->
                file.imports
                    .filter { it.name.startsWith("android.") || it.name.startsWith("androidx.") }
                    .map { "${file.path}: imports ${it.name}" }
            }

        assertTrue(
            offenders.isEmpty(),
            "An `engine:*:api` module is a pure contract, so it must not name an Android type " +
                "(ARD section 5.2 rule 2). Found:\n${offenders.joinToString("\n")}",
        )
    }

    @Test
    fun `a core module does not name a feature`() {
        // A core module that knew about a screen would make the feature-API seam pointless: the whole
        // reason `feature/x/api` exists is so that nothing below it has to name a feature type.
        val offenders = ProjectShape.productionScope()
            .files
            .filter { file -> ProjectShape.moduleOf(file.path)?.let { ProjectShape.kindOf(it) == "core" } == true }
            .flatMap { file ->
                file.imports
                    .filter { it.name.startsWith("app.openscanner.feature.") }
                    .map { "${file.path}: imports ${it.name}" }
            }

        assertTrue(
            offenders.isEmpty(),
            "A `core` module must not name a feature type; put the type in a `feature:*:api` module " +
                "and let the feature depend on it (ADR-0014). Found:\n${offenders.joinToString("\n")}",
        )
    }

    private companion object {
        /**
         * `Color(0xFF…)` — how a hard-coded colour is actually written. `Color(0x` matches the hex
         * literal form and not `Color(red, green, blue)`, which a converted token would not use.
         */
        val COLOR_LITERAL = Regex("""\bColor\(0x""")

        /** `FontFamily(` — a named family, as opposed to a `TypeTokens` style. */
        val FONT_FAMILY = Regex("""\bFontFamily\s*\(""")

        /**
         * The one file allowed to name a colour, by path suffix.
         *
         * `EnhancePanel.swatchColours` maps a filter's `Tone` to the two colours its swatch is drawn in.
         * Those are the *filter's* palette — a sample of what it does to a photograph — not the app's
         * chrome, so they are content rather than theme, and `ColorTokens` is the wrong home for them.
         *
         * **Task 1.6-06 removes this exception**: it replaces the swatches with real downscaled
         * thumbnails, at which point the mapping goes and this list becomes empty. The test above fails
         * when that happens, so the entry cannot be forgotten.
         */
        val ALLOWED_COLOUR_FILES = listOf(
            "feature/editor/impl/src/main/kotlin/app/openscanner/feature/editor/impl/EnhancePanel.kt",
        )

        /**
         * Every way this project could open a socket. `okhttp3` and `retrofit2` are listed although
         * neither is a dependency yet: the rule should fail on the commit that adds one, not after
         * someone notices the ledger has a gap.
         */
        val NETWORK_IMPORTS = listOf(
            "java.net.",
            "javax.net.",
            "okhttp3.",
            "retrofit2.",
        )
    }
}
