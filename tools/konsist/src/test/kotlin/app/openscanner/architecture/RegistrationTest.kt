// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.architecture

import org.junit.Test
import kotlin.test.assertTrue

/**
 * The registration rules (M1 plan 1.1-06).
 *
 * ADR-0014 makes a contribution an ordinary class that the shell *finds*. There is no annotation
 * processor and no service loader, which is the point — a graph that needs no code generation is a graph
 * that cannot break a build for a reason unrelated to the code — but the cost is that forgetting to list
 * a contribution is silent. A settings section that is never constructed and an `EntryInstaller` that is
 * never called both look exactly like a file that works.
 *
 * These two rules make forgetting loud, and they are the reason the shell's list can stay hand-written
 * instead of becoming generated.
 *
 * Both read declarations from source text rather than through Konsist's typed declaration API: the
 * question is "does this class implement that interface", and a text match on the supertype list answers
 * it without depending on which `KoClassDeclaration` accessor the pinned Konsist version exposes.
 */
class RegistrationTest {
    @Test
    fun `every EntryInstaller is registered in the shell`() {
        // A new implementation that is not in `appContainerEntryInstallers` compiles, ships, and does
        // nothing: its screens have no route, which reads as a navigation bug rather than a missing line.
        val declarations = declareImplementationsOf("EntryInstaller")
        val shellText = sourceTextOf("app/shell/ShellContributions.kt")

        val unregistered = declarations.filterNot { shellText.contains(it) }.sorted()

        assertTrue(
            unregistered.isEmpty(),
            "Every `EntryInstaller` must be constructed in `appContainerEntryInstallers`, or its " +
                "screens have no route (ADR-0014). Missing: $unregistered",
        )
    }

    @Test
    fun `every navigation key has a serializer`() {
        // Navigation 3 restores the back stack through the `SerializersModule` in `EntryInstaller.kt`. A
        // `NavKey` that is not registered there works until the process is killed, at which point the
        // back stack cannot be deserialised and the app opens on the wrong screen — a failure that only
        // ever appears after process death, which is why it is a rule rather than a review note.
        val declarations = declareImplementationsOf("NavKey")
        val navigationText = sourceTextOf(
            "core/navigation/src/main/kotlin/app/openscanner/core/navigation/EntryInstaller.kt",
        )

        val unregistered = declarations.filterNot { navigationText.contains("subclass($it::class)") }.sorted()

        assertTrue(
            unregistered.isEmpty(),
            "Every `NavKey` must be registered with `subclass(...)` in `AppRouteSerializers`, or the " +
                "back stack cannot be restored after process death (ADR-0001). Missing: $unregistered",
        )
    }

    /**
     * The names of every non-abstract class declaring [interfaceName] as a supertype.
     *
     * `data object ShellEntries : EntryInstaller` and
     * `class CameraEntries(...) : EntryInstaller {` are both matched; an `interface` or an `abstract
     * class` is not, because those are the seam itself rather than a contribution to it.
     */
    private fun declareImplementationsOf(interfaceName: String): List<String> =
        ProjectShape.productionScope()
            .files
            .flatMap { file ->
                DECLARATION.findAll(file.text)
                    .filter { match ->
                        val declaration = match.groupValues[1]
                        !declaration.contains("interface") &&
                            !declaration.contains("abstract") &&
                            match.groupValues[3].contains(interfaceName)
                    }
                    .map { match -> match.groupValues[2] }
                    .toList()
            }
            .toList()

    private fun sourceTextOf(pathSuffix: String): String =
        ProjectShape.productionScope()
            .files
            .firstOrNull { it.path.replace('\\', '/').endsWith(pathSuffix) }
            ?.text
            ?: error("$pathSuffix not found, so the rule cannot check anything")

    private companion object {
        /**
         * A class or object declaration through to its supertype list.
         *
         * Group 1 is the declaration keyword and its modifiers, group 2 the simple name, group 3 the
         * supertypes. The supertype group stops at `{` **or at a line end**, which is what lets a
         * constructor span lines:
         *
         * ```
         * data object ShellEntries : EntryInstaller {
         * class CameraEntries(
         *     private val navigator: AppNavigator,
         * ) : EntryInstaller {
         * ```
         *
         * Both match. A declaration that names no supertype gives an empty group 3 and is filtered out by
         * the `contains` check rather than by a second pattern.
         */
        val DECLARATION = Regex(
            """(?m)^((?:(?:public|internal|private|open|sealed|data|value|abstract|enum)\s+)*(?:class|object))\s+""" +
                """(\w+)[^\r\n{]*?((?::[^{\r\n]*)?)\{?""",
        )
    }
}
