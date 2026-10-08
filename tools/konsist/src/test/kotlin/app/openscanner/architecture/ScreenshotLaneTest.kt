// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.architecture

import com.lemonappdev.konsist.api.Konsist
import org.junit.Test
import kotlin.test.assertTrue

/**
 * The screenshot lane's own precondition (M1 plan 1.1-11).
 *
 * **Robolectric draws an accessibility overlay unless `@GraphicsMode(NATIVE)` is on the test class, and
 * overlay images look like perfectly good screenshots.** Every baseline in this repository was one until
 * 1.1-11 was revisited: coloured rectangles labelled `Node at (l=20.0, t=12.0, …)` with `Text = [Library]`,
 * at 1169×1313, with the right theme palette. `verifyRoborazzi` passed, and so did the perturbation check
 * that was supposed to prove the lane worked — because a perturbed overlay differs from another overlay
 * just as reliably as a perturbed render does.
 *
 * That is why this is a rule and not a comment. Nothing about a screenshot test's *code* is wrong when the
 * annotation is missing; the failure is entirely in the image, and the image is the one artefact no other
 * gate reads. Two classes were copied from a third during 1.1-11 and inherited the omission, which is
 * exactly how it would happen again.
 *
 * ## Why it is not a Gradle convention
 *
 * It was considered and rejected: `@GraphicsMode` is read by Robolectric from the class it is running, and
 * there is no repository-wide equivalent — `robolectric.properties` cannot set it, and the `Test` task's
 * JVM arguments cannot either. A convention plugin could add a *system property* via `jvmArgs`, but a
 * JVM-wide default is a weaker statement than the annotation: it would also change every non-screenshot
 * Robolectric test in the module, and it would leave no evidence in the test class that the mode matters.
 * A source rule states the requirement where the requirement lives.
 */
class ScreenshotLaneTest {
    /**
     * Every test class whose name says it captures a screenshot must ask Robolectric for real rendering.
     *
     * The class-name convention is load-bearing: `OsScreenshotRule` is the only thing that writes a
     * baseline, and every test that uses it is named `…ScreenshotTest`. A rule keyed on the name is
     * therefore checking exactly the set of files that produce images.
     */
    @Test
    fun `every screenshot test renders with the native graphics mode`() {
        val classes = screenshotTestClasses()

        assertTrue(
            classes.size >= 5,
            "The scan found only ${classes.size} screenshot test classes, but the build has at least " +
                "five. A rule that inspects nothing passes for ever, which is this repository's most " +
                "expensive recurring bug.",
        )

        val missing = classes
            .filterNot { (_, text) -> NATIVE_GRAPHICS.containsMatchIn(text) }
            .map { (path, _) -> path }

        assertTrue(
            missing.isEmpty(),
            "Without `@GraphicsMode(GraphicsMode.Mode.NATIVE)` Robolectric does not render the UI: " +
                "`captureRoboImage` writes a coloured semantics overlay instead, and a baseline of an " +
                "overlay compares equal to another overlay for ever. Add the annotation and re-record " +
                "(`recordRoborazzi*`). Found:\n${missing.joinToString("\n")}",
        )
    }

    /**
     * `(path, source text)` for every `*ScreenshotTest` under any module's test source set.
     *
     * **`it.name` has no extension** — `DesignGalleryScreenshotTest`, not
     * `DesignGalleryScreenshotTest.kt`. Konsist's `KoFile.name` is the file's base name, and a predicate
     * of `endsWith("ScreenshotTest.kt")` matches nothing at all while looking entirely correct. It failed
     * this rule's own non-emptiness guard, which is the only reason the mistake was visible; without that
     * assertion the rule would have swept zero files and passed.
     */
    private fun screenshotTestClasses(): List<Pair<String, String>> =
        Konsist.scopeFromProject()
            .files
            .filter { it.path.replace('\\', '/').contains("/src/test/") }
            .filter { it.name.endsWith("ScreenshotTest") }
            .map { it.path to it.text }

    private companion object {
        /** The annotation that asks Robolectric for a real canvas; see this class's KDoc. */
        val NATIVE_GRAPHICS = Regex("""@GraphicsMode\s*\(\s*GraphicsMode\.Mode\.NATIVE\s*\)""")
    }
}
