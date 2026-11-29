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
        // A *content* colour would belong with its content and not in `ColorTokens`; the one that did (the filter
        // swatches) went away in 1.6-06 when they became real thumbnails. A new exception is named in
        // `ALLOWED_COLOUR_FILES`, and `the colour exception is still needed` fails the moment it stops being true.
        val offenders = ProjectShape.productionFiles()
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
            ProjectShape.productionFiles()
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
        val offenders = ProjectShape.productionFiles()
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
        val offenders = ProjectShape.productionFiles()
            .filter { file -> ProjectShape.moduleOf(file.path)?.let { it != ":core:security" } == true }
            .flatMap { file ->
                file.imports
                    .filter { import ->
                        NETWORK_IMPORTS.any { import.name.startsWith(it) } && import.name !in PARSE_ONLY_IMPORTS
                    }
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
        val offenders = ProjectShape.productionFiles()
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
        //
        // The one exception is `core:testing`, which is test-only (the rule above keeps every `src/main` from depending
        // on it) and names a feature's *api* types so a fake can implement them: `FakeCaptureContext` is the
        // `CaptureContext` a capture mode is tested against, with no camera (M1 1.7-02). It is the same exception
        // `ModuleGraph.findingFor` makes, and it stops at an `api` module: an `impl` is still refused.
        val offenders = ProjectShape.productionFiles()
            .filter { file -> ProjectShape.moduleOf(file.path)?.let { ProjectShape.kindOf(it) == "core" } == true }
            .flatMap { file ->
                val testFixtures = ProjectShape.moduleOf(file.path) == ":core:testing"
                file.imports
                    .filter { it.name.startsWith("app.openscanner.feature.") }
                    .filterNot { testFixtures && it.name.contains(".contract.") }
                    .map { "${file.path}: imports ${it.name}" }
            }

        assertTrue(
            offenders.isEmpty(),
            "A `core` module must not name a feature type; put the type in a `feature:*:api` module " +
                "and let the feature depend on it (ADR-0014). Found:\n${offenders.joinToString("\n")}",
        )
    }

    @Test
    fun `no regex scan makes a matcher per match`() {
        // DEFERRALS 1.24-02: Kotlin's `Regex.findAll`, and the lambda form of `Regex.replace`, make a new matcher for every match, and
        // on Android each one copies the whole input into native memory until the collector runs. Over a document's text that took a
        // Lite phone's native memory up by about 90 MB. `findAllIn` and `replaceEach` in `core:model` use one matcher.
        val offenders = ProjectShape.productionFiles()
            .filterNot { file -> file.path.replace('\\', '/').endsWith("core/model/RegexScan.kt") }
            .flatMap { file ->
                file.text.lineSequence().withIndex()
                    .filter { (_, line) -> PER_MATCH_SCAN.containsMatchIn(line) }
                    .map { (index, line) -> "${file.path}:${index + 1}: ${line.trim()}" }
                    .toList()
            }

        assertTrue(
            offenders.isEmpty(),
            "Scan with `findAllIn` or `replaceEach` (core:model RegexScan.kt), not `findAll` or `replace(input) { }`, which copy " +
                "the input into native memory once per match on Android. Found:\n${offenders.joinToString("\n")}",
        )
    }

    private companion object {
        /**
         * `Color(0xFF…)` — how a hard-coded colour is actually written. `Color(0x` matches the hex
         * literal form and not `Color(red, green, blue)`, which a converted token would not use.
         */
        val COLOR_LITERAL = Regex("""\bColor\(0x""")

        /** `.findAll(`, or `.replace(` with one argument and a trailing lambda: the scans that make a matcher per match. */
        val PER_MATCH_SCAN = Regex("""\.findAll\(|\.replace\([^(),]*(?:\([^()]*\))?[^(),]*\)\s*\{""")

        /** `FontFamily(` — a named family, as opposed to a `TypeTokens` style. */
        val FONT_FAMILY = Regex("""\bFontFamily\s*\(""")

        /**
         * The files allowed to name a colour, by path suffix: none since 1.6-06, when the filter swatches stopped being
         * hand-picked colour pairs and became real thumbnails of the page. The list stays so a future exception has
         * somewhere to be written down, and `the colour exception is still needed` keeps it honest.
         */
        val ALLOWED_COLOUR_FILES = emptyList<String>()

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

        /**
         * The `java.net` names that parse or encode an address and open nothing. A file that reads a link the
         * person typed (`WebPages`, `PaymentCodes`, the flow importer) is not a second way out. This mirrors
         * `ZeroEgressTest`, which owns the same allowlist for the same reason.
         */
        val PARSE_ONLY_IMPORTS = setOf(
            "java.net.IDN",
            "java.net.URI",
            "java.net.URISyntaxException",
            "java.net.URLDecoder",
            "java.net.URLEncoder",
            "java.net.MalformedURLException",
        )
    }
}
