// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.GradleException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The module generator's output (M1 plan 1.1-20).
 *
 * **This test exists because the first version of `newModule` produced modules that failed their own
 * gates.** It generated `-Pname=probe-thing` as a package segment containing an underscore, and named its
 * placeholder `ProbeThingImplMarker.kt` while the declaration was `ProbeThingImplMarker` — two ktlint
 * violations, in the scaffold, on the day a module is created. Running `ktlintCheck` over the output is
 * what found them; asserting the *rules* here is what stops them coming back.
 *
 * The assertions are deliberately about properties rather than exact file text. A scaffold's wording will
 * change; what must not change is that every generated `.kt` file states its licence, that its file name
 * matches its declaration, and that its package is a legal Java package.
 */
class ModuleScaffoldTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a feature becomes an api module and an impl module`() {
        val plan = planModule(kind = "feature", name = "scan", root = temp.root)

        assertEquals(":feature:scan", plan.path)
        assertTrue(
            plan.files.keys.any { it.path.replace('\\', '/').contains("feature/scan/api/build.gradle.kts") },
            "a feature needs an `api` module: its contract is what other features may depend on",
        )
        assertTrue(
            plan.files.keys.any { it.path.replace('\\', '/').contains("feature/scan/impl/build.gradle.kts") },
        )
    }

    @Test
    fun `an engine is one module, because its interface is its api`() {
        val plan = planModule(kind = "engine", name = "ocr", root = temp.root)

        assertEquals(":engine:ocr", plan.path)
        val buildFiles = plan.files.keys.filter { it.name == "build.gradle.kts" }
        assertEquals(
            1,
            buildFiles.size,
            "an engine is a single module; a split would put its API behind a second build that nothing " +
                "else in the repository has",
        )
    }

    @Test
    fun `every generated Kotlin file states its licence`() {
        // `spdxCheck` fails a source file without the identifier, so a scaffold that omits it makes a
        // module that cannot pass `verifyAll` until somebody notices.
        val plan = planModule(kind = "feature", name = "scan", root = temp.root)
        val kotlinFiles = plan.files.filterKeys { it.extension == "kt" }

        assertTrue(kotlinFiles.isNotEmpty(), "the generator must produce Kotlin, not only build files")
        kotlinFiles.forEach { (file, content) ->
            assertTrue(
                content.contains("SPDX-License-Identifier: AGPL-3.0-or-later"),
                "${file.name} does not state its licence, so `spdxCheck` would fail the new module",
            )
        }
    }

    @Test
    fun `a generated class is named after its file`() {
        // ktlint's `filename` rule: a file holding one top-level declaration must be named after it. The
        // first version wrote `ProbeThingImplMarker.kt` for `object ProbeThingImplMarker`, which is the
        // violation this asserts against.
        val plan = planModule(kind = "feature", name = "scan", root = temp.root)

        plan.files.filterKeys { it.extension == "kt" && it.parentFile.name == "kotlin" }.forEach { (file, content) ->
            val declaration = Regex("""(?m)^(?:internal )?(?:class|object|interface)\s+(\w+)""")
                .find(content)
                ?.groupValues
                ?.get(1)
                ?: return@forEach
            assertEquals(
                declaration,
                file.nameWithoutExtension,
                "ktlint's `filename` rule requires the file to be named after its declaration",
            )
        }
        assertTrue(
            plan.files.keys.any { it.extension == "kt" && it.parentFile.name != "kotlin" },
            "a test file is expected too",
        )
    }

    @Test
    fun `the package is a legal Java package`() {
        // ktlint's `package-name` forbids underscores and Kotlin forbids hyphens, so a multi-word name has
        // nowhere to go. The generator rejects one instead of mangling it.
        val plan = planModule(kind = "feature", name = "idcard", root = temp.root)

        plan.files.filterKeys { it.extension == "kt" }.forEach { (file, content) ->
            val packageName = Regex("""(?m)^package\s+(\S+)""").find(content)?.groupValues?.get(1)
            assertTrue(packageName != null, "${file.name} declares no package")
            assertTrue(
                packageName!!.split('.').all { it.matches(Regex("[a-z][a-z0-9]*")) },
                "`$packageName` is not a legal Java package; a segment may not have a hyphen or an underscore",
            )
        }
    }

    @Test
    fun `a name that cannot be a package is rejected rather than renamed`() {
        // Silently turning `my-feature` into `myfeature` would produce a module whose name nobody chose,
        // and the developer would find out from a diff rather than from an error.
        listOf("my-feature", "my_feature", "MyFeature", "1feature", "") .forEach { name ->
            assertFailsWith<GradleException>("`$name` should have been rejected") {
                planModule(kind = "feature", name = name, root = temp.root)
            }
        }
    }

    @Test
    fun `a missing or unknown kind is rejected with the valid list`() {
        assertFailsWith<GradleException> { planModule(kind = null, name = "scan", root = temp.root) }
        assertFailsWith<GradleException> { planModule(kind = "feature", name = null, root = temp.root) }

        val failure = assertFailsWith<GradleException> {
            planModule(kind = "widget", name = "scan", root = temp.root)
        }
        assertTrue(
            failure.message!!.contains("feature"),
            "the message must list the kinds that do exist, or the reader has to find them",
        )
    }

    @Test
    fun `the verify hint names tasks that exist`() {
        // `:feature:scan:ktlintCheck` does not exist — `:feature:scan` is a folder, and the projects are
        // its `api` and `impl` children. The first version printed exactly that non-existent path.
        val feature = planModule(kind = "feature", name = "scan", root = temp.root)
        assertTrue(feature.verifyHint().contains(":feature:scan:api:ktlintCheck"))
        assertTrue(feature.verifyHint().contains(":feature:scan:impl:ktlintCheck"))

        val engine = planModule(kind = "engine", name = "ocr", root = temp.root)
        assertEquals(":engine:ocr:ktlintCheck", engine.verifyHint())
    }

    @Test
    fun `the plan writes nothing`() {
        // Planning and writing are separate so this test can run without touching the repository. If
        // `planModule` ever started writing, a test run would create modules.
        val before = temp.root.listFiles()?.size ?: 0
        planModule(kind = "feature", name = "scan", root = temp.root)
        assertEquals(before, temp.root.listFiles()?.size ?: 0)
        assertEquals(0, File(temp.root, "feature").let { if (it.exists()) it.walk().count() else 0 })
    }
}
